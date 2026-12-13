package com.oozly.core.storage.engine;

import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.SearchableSegment;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.model.StoredDocumentInfo;
import com.oozly.core.storage.segment.SegmentReader;

import java.io.IOException;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Snapshot-scoped view pairing a shared SegmentResource with generation-specific tombstones.
 */
final class SegmentHandle implements SearchableSegment {

    private final SegmentResource resource;
    private final BitSet committedDeleted;
    private final String deleteFileName;
    private final long deleteGeneration;
    private final Map<IndexField, Long> liveTokenSums;

    SegmentHandle(
            SegmentResource resource,
            BitSet committedDeleted,
            String deleteFileName,
            long deleteGeneration
    ) {
        this.resource = resource;
        this.committedDeleted = committedDeleted == null ? new BitSet() : (BitSet) committedDeleted.clone();
        this.deleteFileName = deleteFileName;
        this.deleteGeneration = deleteGeneration;
        this.liveTokenSums = computeLiveTokenSums(resource.reader(), this.committedDeleted);
    }

    void retain() {
        resource.retain();
    }

    void markRetired() {
        resource.markRetired();
    }

    void release() {
        resource.release();
    }

    SegmentResource resource() {
        return resource;
    }

    SegmentReader reader() {
        return resource.reader();
    }

    BitSet copyDeletedBitSet() {
        return (BitSet) committedDeleted.clone();
    }

    String segmentId() {
        return resource.reader().metadata().segmentId();
    }

    String deleteFileName() {
        return deleteFileName;
    }

    long deleteGeneration() {
        return deleteGeneration;
    }

    @Override
    public int liveDocCount() {
        return resource.reader().docCount() - committedDeleted.cardinality();
    }

    @Override
    public int maxDocIdExclusive() {
        return resource.reader().docCount();
    }

    @Override
    public boolean isLive(int localDocId) {
        return localDocId >= 0 && localDocId < resource.reader().docCount() && !committedDeleted.get(localDocId);
    }

    @Override
    public long fieldTokenSum(IndexField field) {
        return liveTokenSums.getOrDefault(field, 0L);
    }

    @Override
    public int docLength(IndexField field, int localDocId) {
        return resource.reader().docLength(field, localDocId);
    }

    @Override
    public int docFreq(IndexField field, String analyzedTerm) {
        return countLiveDocFreq(resource.reader(), committedDeleted, field, analyzedTerm);
    }

    @Override
    public Optional<PostingsCursor> liveCursor(IndexField field, String analyzedTerm) throws IOException {
        return resource.reader().postingsCursor(field, analyzedTerm, committedDeleted);
    }

    @Override
    public StoredDocumentInfo storedDocument(int localDocId) throws IOException {
        SearchDocument doc = resource.reader().readStoredDocument(localDocId);
        String body = doc.body();
        String snippet = body.length() <= 240 ? body : body.substring(0, 240) + "...";
        return new StoredDocumentInfo(localDocId, doc.docId(), doc.title(), snippet,
                doc.publishedAt(), doc.inboundLinkCount());
    }

    SearchableSegment withExtraDeletes(BitSet extraDeletes) {
        if (extraDeletes == null || extraDeletes.isEmpty()) {
            return this;
        }
        BitSet combined = (BitSet) committedDeleted.clone();
        combined.or(extraDeletes);
        return new ExtraDeletesView(resource.reader(), combined);
    }

    private static int countLiveDocFreq(SegmentReader reader, BitSet deleted, IndexField field, String analyzedTerm) {
        if (deleted.isEmpty()) {
            return reader.docFreq(field, analyzedTerm);
        }
        int liveDocs = reader.docCount() - deleted.cardinality();
        if (liveDocs <= 0) {
            return 0;
        }
        try {
            Optional<PostingsCursor> cursorOpt = reader.postingsCursor(field, analyzedTerm, deleted);
            if (cursorOpt.isEmpty()) {
                return 0;
            }
            PostingsCursor cursor = cursorOpt.get();
            int count = 0;
            while (cursor.nextDoc() != PostingsCursor.NO_MORE_DOCS) {
                count++;
            }
            return count;
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("Failed counting live docFreq for segment "
                    + reader.metadata().segmentId(), ex);
        }
    }

    private static Map<IndexField, Long> computeLiveTokenSums(SegmentReader reader, BitSet deleted) {
        Map<IndexField, Long> sums = new HashMap<>();
        for (IndexField field : IndexField.values()) {
            long sum = 0L;
            if (deleted.isEmpty()) {
                sum = reader.metadata().fieldTokenSums().getOrDefault(field, 0L);
            } else {
                for (int i = 0; i < reader.docCount(); i++) {
                    if (!deleted.get(i)) {
                        sum += reader.docLength(field, i);
                    }
                }
            }
            sums.put(field, sum);
        }
        return sums;
    }

    private static final class ExtraDeletesView implements SearchableSegment {
        private final SegmentReader reader;
        private final BitSet combinedDeleted;
        private final Map<IndexField, Long> tokenSums;

        private ExtraDeletesView(SegmentReader reader, BitSet combinedDeleted) {
            this.reader = reader;
            this.combinedDeleted = combinedDeleted;
            this.tokenSums = computeLiveTokenSums(reader, combinedDeleted);
        }

        @Override
        public int liveDocCount() {
            return reader.docCount() - combinedDeleted.cardinality();
        }

        @Override
        public int maxDocIdExclusive() {
            return reader.docCount();
        }

        @Override
        public boolean isLive(int localDocId) {
            return localDocId >= 0 && localDocId < reader.docCount() && !combinedDeleted.get(localDocId);
        }

        @Override
        public long fieldTokenSum(IndexField field) {
            return tokenSums.getOrDefault(field, 0L);
        }

        @Override
        public int docLength(IndexField field, int localDocId) {
            return reader.docLength(field, localDocId);
        }

        @Override
        public int docFreq(IndexField field, String analyzedTerm) {
            return countLiveDocFreq(reader, combinedDeleted, field, analyzedTerm);
        }

        @Override
        public Optional<PostingsCursor> liveCursor(IndexField field, String analyzedTerm) throws IOException {
            return reader.postingsCursor(field, analyzedTerm, combinedDeleted);
        }

        @Override
        public StoredDocumentInfo storedDocument(int localDocId) throws IOException {
            SearchDocument doc = reader.readStoredDocument(localDocId);
            String body = doc.body();
            String snippet = body.length() <= 240 ? body : body.substring(0, 240) + "...";
            return new StoredDocumentInfo(localDocId, doc.docId(), doc.title(), snippet,
                    doc.publishedAt(), doc.inboundLinkCount());
        }
    }
}
