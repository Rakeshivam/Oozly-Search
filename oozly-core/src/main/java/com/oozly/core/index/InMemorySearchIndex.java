package com.oozly.core.index;

import com.oozly.core.analysis.AnalyzedToken;
import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.model.StoredDocumentInfo;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Deterministic in-memory multi-field inverted index supporting title and body fields,
 * positional postings, document length statistics, and idempotent document replacement.
 */
public final class InMemorySearchIndex implements SearchableSegment {

    private static final int SNIPPET_MAX_CHARS = 240;

    private final TextAnalyzer analyzer;
    private final Map<IndexField, FieldInvertedIndex> fields = new EnumMap<>(IndexField.class);
    private final List<StoredDocumentInfo> storedDocs = new ArrayList<>();
    private final Map<String, Integer> externalIdToInternalId = new HashMap<>();
    private final BitSet deletedDocs = new BitSet();

    public InMemorySearchIndex() {
        this(StandardAnalyzer.defaultAnalyzer());
    }

    public InMemorySearchIndex(TextAnalyzer analyzer) {
        this.analyzer = Objects.requireNonNull(analyzer, "analyzer must not be null");
        for (IndexField field : IndexField.values()) {
            fields.put(field, new FieldInvertedIndex(field));
        }
    }

    public int indexDocument(SearchDocument document) {
        Objects.requireNonNull(document, "document must not be null");
        Integer existingInternalId = externalIdToInternalId.get(document.docId());
        if (existingInternalId != null) {
            deleteInternal(existingInternalId);
        }

        int internalDocId = storedDocs.size();
        externalIdToInternalId.put(document.docId(), internalDocId);

        String snippet = buildSnippet(document.body());
        storedDocs.add(new StoredDocumentInfo(
                internalDocId,
                document.docId(),
                document.title(),
                snippet,
                document.publishedAt(),
                document.inboundLinkCount()
        ));

        for (IndexField field : IndexField.values()) {
            List<AnalyzedToken> tokens = analyzer.analyze(field, document.fieldText(field));
            fields.get(field).index(internalDocId, tokens);
        }
        return internalDocId;
    }

    public void indexAll(List<SearchDocument> documents) {
        for (SearchDocument doc : documents) {
            indexDocument(doc);
        }
    }

    public boolean deleteByDocId(String externalDocId) {
        Integer internalId = externalIdToInternalId.remove(externalDocId);
        if (internalId == null) {
            return false;
        }
        deleteInternal(internalId);
        return true;
    }

    @Override
    public boolean isLive(int internalDocId) {
        return internalDocId >= 0
                && internalDocId < storedDocs.size()
                && !deletedDocs.get(internalDocId);
    }

    @Override
    public int maxDocIdExclusive() {
        return storedDocs.size();
    }

    public int totalAllocatedDocs() {
        return storedDocs.size();
    }

    @Override
    public int liveDocCount() {
        return storedDocs.size() - deletedDocs.cardinality();
    }

    @Override
    public long fieldTokenSum(IndexField field) {
        return fields.get(field).lengthStats().liveTotalTokens();
    }

    @Override
    public int docLength(IndexField field, int localDocId) {
        return fields.get(field).lengthStats().lengthOf(localDocId);
    }

    @Override
    public int docFreq(IndexField field, String analyzedTerm) {
        if (deletedDocs.isEmpty()) {
            return fields.get(field).termDictionary().docFreq(analyzedTerm);
        }
        Optional<PostingsCursor> cursorOpt = liveCursor(field, analyzedTerm);
        if (cursorOpt.isEmpty()) {
            return 0;
        }
        PostingsCursor cursor = cursorOpt.get();
        int count = 0;
        while (cursor.nextDoc() != PostingsCursor.NO_MORE_DOCS) {
            count++;
        }
        return count;
    }

    @Override
    public StoredDocumentInfo storedDocument(int localDocId) {
        return storedDocs.get(localDocId);
    }

    public StoredDocumentInfo documentInfo(int internalDocId) {
        return storedDocs.get(internalDocId);
    }

    public FieldInvertedIndex fieldIndex(IndexField field) {
        return fields.get(field);
    }

    @Override
    public Optional<PostingsCursor> liveCursor(IndexField field, String analyzedTerm) {
        Optional<PostingsCursor> raw = fields.get(field).cursor(analyzedTerm);
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        if (deletedDocs.isEmpty()) {
            return raw;
        }
        return Optional.of(new LiveFilteringCursor(raw.get(), deletedDocs));
    }

    public TextAnalyzer analyzer() {
        return analyzer;
    }

    public void trimToSize() {
        for (FieldInvertedIndex index : fields.values()) {
            index.termDictionary().trimToSize();
        }
    }

    private void deleteInternal(int internalDocId) {
        if (!deletedDocs.get(internalDocId)) {
            deletedDocs.set(internalDocId);
            for (FieldInvertedIndex fieldIndex : fields.values()) {
                fieldIndex.tombstone(internalDocId);
            }
        }
    }

    private static String buildSnippet(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        String collapsed = body.replaceAll("\\s+", " ").trim();
        if (collapsed.length() <= SNIPPET_MAX_CHARS) {
            return collapsed;
        }
        return collapsed.substring(0, SNIPPET_MAX_CHARS) + "...";
    }

    private static final class LiveFilteringCursor implements PostingsCursor {
        private final PostingsCursor delegate;
        private final BitSet deletedDocs;

        private LiveFilteringCursor(PostingsCursor delegate, BitSet deletedDocs) {
            this.delegate = delegate;
            this.deletedDocs = deletedDocs;
        }

        @Override
        public int docId() {
            return delegate.docId();
        }

        @Override
        public int termFreq() {
            return delegate.termFreq();
        }

        @Override
        public int positionAt(int index) {
            return delegate.positionAt(index);
        }

        @Override
        public int nextDoc() {
            int doc;
            while ((doc = delegate.nextDoc()) != NO_MORE_DOCS) {
                if (!deletedDocs.get(doc)) {
                    return doc;
                }
            }
            return NO_MORE_DOCS;
        }

        @Override
        public int advance(int targetDocId) {
            int doc = delegate.advance(targetDocId);
            while (doc != NO_MORE_DOCS && deletedDocs.get(doc)) {
                doc = delegate.nextDoc();
            }
            return doc;
        }

        @Override
        public int docFreq() {
            return delegate.docFreq();
        }
    }
}
