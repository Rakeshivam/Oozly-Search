package com.oozly.core.index;

import com.oozly.core.analysis.AnalyzedToken;
import com.oozly.core.model.IndexField;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Inverted index structures (TermDictionary, PostingsLists, and DocumentLengthStats) for a single field.
 */
public final class FieldInvertedIndex {

    private final IndexField field;
    private final TermDictionary termDictionary = new TermDictionary();
    private final DocumentLengthStats lengthStats = new DocumentLengthStats();

    public FieldInvertedIndex(IndexField field) {
        this.field = field;
    }

    public void index(int internalDocId, List<AnalyzedToken> tokens) {
        lengthStats.record(internalDocId, tokens.size());
        if (tokens.isEmpty()) {
            return;
        }

        // Preserve deterministic term encounter order while collecting primitive position buffers.
        Map<String, PrimitiveIntBuilder> perTermPositions = new LinkedHashMap<>();
        for (AnalyzedToken token : tokens) {
            perTermPositions
                    .computeIfAbsent(token.term(), ignored -> new PrimitiveIntBuilder())
                    .add(token.position());
        }

        for (Map.Entry<String, PrimitiveIntBuilder> entry : perTermPositions.entrySet()) {
            PrimitiveIntBuilder posBuf = entry.getValue();
            PostingsList postings = termDictionary.getOrCreate(entry.getKey());
            postings.append(internalDocId, posBuf.array(), posBuf.size());
        }
    }

    public void tombstone(int internalDocId) {
        lengthStats.tombstone(internalDocId);
    }

    public Optional<PostingsCursor> cursor(String term) {
        return termDictionary.lookup(term).map(PostingsList::cursor);
    }

    public IndexField field() {
        return field;
    }

    public TermDictionary termDictionary() {
        return termDictionary;
    }

    public DocumentLengthStats lengthStats() {
        return lengthStats;
    }

    private static final class PrimitiveIntBuilder {
        private int[] values = new int[4];
        private int count = 0;

        void add(int value) {
            if (count == values.length) {
                values = Arrays.copyOf(values, values.length << 1);
            }
            values[count++] = value;
        }

        int[] array() {
            return values;
        }

        int size() {
            return count;
        }
    }
}
