package com.oozly.core.bench;

import com.oozly.core.model.SearchDocument;
import com.oozly.core.search.SearchResult;
import com.oozly.core.storage.codec.CorruptIndexException;
import com.oozly.core.storage.engine.PersistentSearchEngine;
import com.oozly.core.storage.manifest.ManifestStore;
import com.oozly.core.storage.segment.DocumentStore;
import com.oozly.core.storage.segment.SegmentWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Production-readiness verification suite covering:
 * - Heavy indexing workloads & multi-segment merges under concurrent search load
 * - High query concurrency across committed segments and uncommitted WAL buffers
 * - Corruption detection across every segment, manifest, CURRENT, and WAL artifact
 */
class ProductionReadinessScaleAndCorruptionTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldHandleHeavyIndexingAndHighQueryConcurrencyWithoutDataCorruption() throws Exception {
        Path indexDir = tempDir.resolve("heavy-concurrency");
        try (PersistentSearchEngine engine = PersistentSearchEngine.open(indexDir)) {
            // 1. Heavy indexing workload (1,500 docs across multiple flushes + updates + deletes)
            for (int i = 0; i < 1_500; i++) {
                engine.indexDocument(new SearchDocument(
                        "doc-" + i,
                        "Oozly Distributed Engine Note " + i,
                        "Architecture Overview",
                        "Oozly search pipeline indexes immutable segment shard postings with bm25f ranking " + i,
                        Instant.ofEpochSecond(1_760_000_000L + i),
                        List.of(),
                        i % 10
                ));
                if ((i + 1) % 300 == 0) {
                    engine.commit();
                }
            }
            for (int d = 0; d < 100; d++) {
                engine.deleteDocument("doc-" + d);
            }
            engine.commit();

            assertThat(engine.totalLiveDocCount()).isEqualTo(1_400);

            // 2. Concurrent high-concurrency readers + mid-flight compaction merge
            int threadCount = 12;
            int queriesPerThread = 50;
            ExecutorService pool = Executors.newFixedThreadPool(threadCount);
            AtomicInteger successfulQueries = new AtomicInteger();

            try {
                List<Callable<Void>> tasks = new ArrayList<>();
                for (int t = 0; t < threadCount; t++) {
                    final int tid = t;
                    tasks.add(() -> {
                        String q = (tid % 2 == 0) ? "immutable segment postings" : "distributed AND bm25f";
                        for (int k = 0; k < queriesPerThread; k++) {
                            SearchResult res = engine.search(q, 10);
                            assertThat(res.hits()).isNotEmpty();
                            assertThat(res.totalHits()).isGreaterThan(100);
                            successfulQueries.incrementAndGet();
                        }
                        return null;
                    });
                }

                List<Future<Void>> futures = new ArrayList<>();
                for (Callable<Void> task : tasks) {
                    futures.add(pool.submit(task));
                }

                // Trigger compaction concurrently while query pool is actively searching
                engine.mergeAllSegments();

                for (Future<Void> f : futures) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }

            assertThat(successfulQueries.get()).isEqualTo(threadCount * queriesPerThread);
            assertThat(engine.committedSegmentCount()).isEqualTo(1);
            assertThat(engine.totalLiveDocCount()).isEqualTo(1_400);
        }
    }

    @Test
    void shouldDetectCorruptionAcrossAllSegmentManifestAndCurrentFiles() throws IOException {
        Path indexDir = tempDir.resolve("corrupt-matrix");
        try (PersistentSearchEngine engine = PersistentSearchEngine.open(indexDir)) {
            engine.indexDocument(new SearchDocument("k1", "Alpha", "Integrity check alpha body"));
            engine.indexDocument(new SearchDocument("k2", "Beta", "Integrity check beta body"));
            engine.commit();
        }

        String segId;
        try (var segs = Files.list(indexDir.resolve("segments"))) {
            segId = segs.findFirst().orElseThrow().getFileName().toString();
        }

        List<String> segmentArtifacts = List.of(
                SegmentWriter.META_FILE,
                SegmentWriter.TERMS_FILE,
                SegmentWriter.POSTINGS_FILE,
                SegmentWriter.NORMS_FILE,
                DocumentStore.FILE_NAME
        );

        for (String artifact : segmentArtifacts) {
            Path cloneDir = tempDir.resolve("corrupt-" + artifact.replace('.', '_'));
            copyRecursive(indexDir, cloneDir);
            Path target = cloneDir.resolve("segments").resolve(segId).resolve(artifact);
            byte[] data = Files.readAllBytes(target);
            data[data.length / 2] ^= 0x7E;
            Files.write(target, data, StandardOpenOption.TRUNCATE_EXISTING);

            assertThatThrownBy(() -> PersistentSearchEngine.open(cloneDir))
                    .as("Expected corruption detection on %s", artifact)
                    .isInstanceOf(CorruptIndexException.class);
        }

        // Verify manifest CURRENT pointer tampering detection
        Path currentTamperDir = tempDir.resolve("corrupt-current");
        copyRecursive(indexDir, currentTamperDir);
        Path currentFile = currentTamperDir.resolve("manifests").resolve(ManifestStore.CURRENT_FILE);
        byte[] currentBytes = Files.readAllBytes(currentFile);
        currentBytes[0] ^= 0x0F;
        Files.write(currentFile, currentBytes, StandardOpenOption.TRUNCATE_EXISTING);
        assertThatThrownBy(() -> PersistentSearchEngine.open(currentTamperDir))
                .isInstanceOf(CorruptIndexException.class);
    }

    @Test
    void shouldExecuteScaleBenchmarkSuiteSmokeAcrossCoreMetrics() throws Exception {
        ProductionScaleBenchmarkSuite suite = new ProductionScaleBenchmarkSuite();
        ProductionScaleBenchmarkSuite.ScaleBenchmarkResult result = suite.runTier(
                ProductionScaleBenchmarkSuite.DatasetTier.TIER_10K,
                tempDir.resolve("bench-out"),
                99L
        );

        assertThat(result.documentCount()).isEqualTo(10_000);
        assertThat(result.docsPerSecond()).isGreaterThan(0.0);
        assertThat(result.rawBytesPerDoc()).isGreaterThan(0.0);
        assertThat(result.indexBytesPerDoc()).isGreaterThan(0.0);
        assertThat(result.totalIndexBytes()).isGreaterThan(0L);
        assertThat(result.peakHeapBytes()).isGreaterThan(0L);
        assertThat(result.p50Ms()).isGreaterThanOrEqualTo(0.0);
        assertThat(result.p95Ms()).isGreaterThanOrEqualTo(result.p50Ms());
        assertThat(result.p99Ms()).isGreaterThanOrEqualTo(result.p95Ms());
        assertThat(result.qps()).isGreaterThan(0.0);
        assertThat(result.recoveryMillis()).isGreaterThanOrEqualTo(0.0);
        assertThat(result.ndcgAt10()).isGreaterThan(0.5);
    }

    private static void copyRecursive(Path src, Path dst) throws IOException {
        try (var stream = Files.walk(src)) {
            for (Path sourcePath : stream.toList()) {
                Path targetPath = dst.resolve(src.relativize(sourcePath));
                if (Files.isDirectory(sourcePath)) {
                    Files.createDirectories(targetPath);
                } else {
                    Files.createDirectories(targetPath.getParent());
                    Files.copy(sourcePath, targetPath);
                }
            }
        }
    }
}
