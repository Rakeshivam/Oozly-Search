package com.oozly.core.storage.engine;

import com.oozly.core.model.SearchDocument;
import com.oozly.core.search.SearchHit;
import com.oozly.core.search.SearchResult;
import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.segment.SegmentWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.assertj.core.api.Assertions.assertThat;

class PersistentEngineCrashAndMergeTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldPersistReopenUpdateDeleteAndMergeSegmentsWithoutMutatingPublishedSegments() throws IOException {
        Path indexDir = tempDir.resolve("oozly-index");

        ChecksumUtils.FileDigest seg1MetaDigestBeforeUpdate;
        try (PersistentSearchEngine engine = PersistentSearchEngine.open(indexDir)) {
            engine.indexDocument(new SearchDocument("d1", "Oozly Crawler", "Distributed crawler with SSRF protection"));
            engine.indexDocument(new SearchDocument("d2", "Old Guide", "Obsolete legacy guide"));
            long gen1 = engine.commit();
            assertThat(gen1).isEqualTo(1L);
            assertThat(engine.committedSegmentCount()).isEqualTo(1);

            seg1MetaDigestBeforeUpdate = ChecksumUtils.digestFile(
                    indexDir.resolve("segments").resolve("seg-00000001").resolve(SegmentWriter.META_FILE));

            // Add another segment and delete d2 + update d1
            engine.indexDocument(new SearchDocument("d3", "BM25 Ranking", "Ranked retrieval with phrase postings"));
            engine.deleteDocument("d2");
            engine.indexDocument(new SearchDocument("d1", "Oozly Crawler V2", "Distributed crawler with DNS pinning"));
            long gen2 = engine.commit();
            assertThat(gen2).isEqualTo(2L);
            assertThat(engine.committedSegmentCount()).isEqualTo(2);

            // Original published segment 1 files must remain completely immutable.
            ChecksumUtils.FileDigest seg1MetaDigestAfterUpdate = ChecksumUtils.digestFile(
                    indexDir.resolve("segments").resolve("seg-00000001").resolve(SegmentWriter.META_FILE));
            assertThat(seg1MetaDigestAfterUpdate.sha256()).isEqualTo(seg1MetaDigestBeforeUpdate.sha256());
        }

        // Reopen after simulated process restart
        try (PersistentSearchEngine reopened = PersistentSearchEngine.open(indexDir)) {
            assertThat(reopened.currentGeneration()).isEqualTo(2L);
            assertThat(reopened.totalLiveDocCount()).isEqualTo(2);
            assertThat(reopened.search("legacy", 10).hits()).isEmpty();
            assertThat(reopened.search("\"dns pinning\"", 10).hits())
                    .extracting(SearchHit::docId)
                    .containsExactly("d1");

            SearchResult preMerge = reopened.search("crawler OR postings", 10);
            long gen3 = reopened.mergeAllSegments();
            assertThat(gen3).isEqualTo(3L);
            assertThat(reopened.committedSegmentCount()).isEqualTo(1);
            assertThat(reopened.totalLiveDocCount()).isEqualTo(2);

            SearchResult postMerge = reopened.search("crawler OR postings", 10);
            assertThat(postMerge.hits()).extracting(SearchHit::docId)
                    .containsExactlyElementsOf(preMerge.hits().stream().map(SearchHit::docId).toList());
        }
    }

    @Test
    void shouldRecoverUncommittedWalDocsAndTruncateIncompleteCrashTailAndCleanStaging() throws IOException {
        Path indexDir = tempDir.resolve("crash-recovery");

        try (PersistentSearchEngine engine = PersistentSearchEngine.open(indexDir)) {
            engine.indexDocument(new SearchDocument("committed-1", "Committed Doc", "Stored safely in segment"));
            engine.commit();

            // Write 2 uncommitted docs to WAL only (no commit before crash)
            engine.indexDocument(new SearchDocument("wal-1", "Uncommitted WAL Doc", "Recovered from write ahead log"));
            engine.indexDocument(new SearchDocument("wal-2", "Second WAL Doc", "Another durable entry"));
        }

        // Simulate crash artifacts: incomplete trailing WAL bytes + partial staging dir + manifest .tmp
        Path walFile = indexDir.resolve("wal").resolve("wal.log");
        Files.write(walFile, new byte[]{0x4F, 0x4F, 0x5A, 0x57, 0x00, 0x01, 0x7F}, StandardOpenOption.APPEND);
        Path orphanStaging = indexDir.resolve("staging").resolve("seg-99999999");
        Files.createDirectories(orphanStaging);
        Files.writeString(orphanStaging.resolve("partial.bin"), "incomplete");
        Files.writeString(indexDir.resolve("manifests").resolve("manifest-v00000099.bin.tmp"), "partial");

        try (PersistentSearchEngine recovered = PersistentSearchEngine.open(indexDir)) {
            assertThat(recovered.wasWalTailTruncatedOnOpen()).isTrue();
            assertThat(Files.exists(orphanStaging)).isFalse();
            assertThat(Files.exists(indexDir.resolve("manifests").resolve("manifest-v00000099.bin.tmp"))).isFalse();
            assertThat(recovered.totalLiveDocCount()).isEqualTo(3);

            assertThat(recovered.search("\"write ahead log\"", 10).hits())
                    .extracting(SearchHit::docId)
                    .containsExactly("wal-1");
        }
    }

    @Test
    void shouldNotDeleteMergedSegmentsWhileActiveSnapshotLeaseRemainsOpen() throws IOException {
        Path indexDir = tempDir.resolve("refcount-gc");

        try (PersistentSearchEngine engine = PersistentSearchEngine.open(indexDir)) {
            engine.indexDocument(new SearchDocument("s1", "First Segment", "Alpha search term"));
            engine.commit();

            // Pin generation 1 via active SnapshotLease (simulating concurrent slow reader)
            SnapshotLease activeLease = engine.acquireCommittedLease();
            Path seg1Dir = indexDir.resolve("segments").resolve("seg-00000001");
            assertThat(Files.exists(seg1Dir)).isTrue();

            engine.indexDocument(new SearchDocument("s2", "Second Segment", "Beta search term"));
            engine.commit();
            engine.mergeAllSegments();

            // Even after mergeAllSegments() commits gen 3, seg-00000001 MUST NOT be deleted while lease is open.
            assertThat(Files.exists(seg1Dir)).isTrue();
            assertThat(activeLease.search("alpha", 10).hits())
                    .extracting(SearchHit::docId)
                    .containsExactly("s1");

            // Once active reader releases its lease, seg-00000001 is cleaned up automatically.
            activeLease.close();
            assertThat(Files.exists(seg1Dir)).isFalse();
            assertThat(engine.search("alpha OR beta", 10).hits())
                    .extracting(SearchHit::docId)
                    .containsExactlyInAnyOrder("s1", "s2");
        }
    }
}
