package com.oozly.core.ranking;

import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.SearchableSegment;
import com.oozly.core.model.IndexField;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Global corpus-wide document counts, average field lengths, and term document frequencies
 * merged across segments or distributed shards for invariant BM25, BM25F, and TF-IDF scoring.
 */
public final class GlobalCorpusStats {

    private final int totalDocuments;
    private final Map<IndexField, Double> avgFieldLengths;
    private final Map<IndexField, Map<String, Integer>> fieldTermDocFreqs;
    private final Map<String, Integer> anyFieldTermDocFreqs;

    public GlobalCorpusStats(
            int totalDocuments,
            Map<IndexField, Double> avgFieldLengths,
            Map<IndexField, Map<String, Integer>> fieldTermDocFreqs,
            Map<String, Integer> anyFieldTermDocFreqs
    ) {
        this.totalDocuments = totalDocuments;
        this.avgFieldLengths = Map.copyOf(avgFieldLengths);
        this.fieldTermDocFreqs = Map.copyOf(fieldTermDocFreqs);
        this.anyFieldTermDocFreqs = Map.copyOf(anyFieldTermDocFreqs);
    }

    public static GlobalCorpusStats merge(List<ShardCorpusStats> shards) {
        int totalDocs = 0;
        Map<IndexField, Long> tokenSums = new EnumMap<>(IndexField.class);
        Map<IndexField, Map<String, Integer>> fieldDfs = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            tokenSums.put(field, 0L);
            fieldDfs.put(field, new HashMap<>());
        }
        Map<String, Integer> anyFieldDfs = new HashMap<>();

        for (ShardCorpusStats shard : shards) {
            totalDocs += shard.liveDocCount();
            for (IndexField field : IndexField.values()) {
                tokenSums.merge(field, shard.fieldTokenSums().getOrDefault(field, 0L), Long::sum);
                Map<String, Integer> shardFieldTerms = shard.fieldTermDocFreqs().getOrDefault(field, Map.of());
                Map<String, Integer> mergedFieldTerms = fieldDfs.get(field);
                for (Map.Entry<String, Integer> entry : shardFieldTerms.entrySet()) {
                    mergedFieldTerms.merge(entry.getKey(), entry.getValue(), Integer::sum);
                }
            }
            for (Map.Entry<String, Integer> entry : shard.anyFieldTermDocFreqs().entrySet()) {
                anyFieldDfs.merge(entry.getKey(), entry.getValue(), Integer::sum);
            }
        }

        Map<IndexField, Double> avgLengths = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            long sum = tokenSums.get(field);
            avgLengths.put(field, totalDocs == 0 ? 0.0 : (double) sum / totalDocs);
        }
        return new GlobalCorpusStats(totalDocs, avgLengths, fieldDfs, anyFieldDfs);
    }

    public static ShardCorpusStats collectShardStats(
            List<? extends SearchableSegment> segments,
            Set<String> queryTerms
    ) {
        int totalDocs = 0;
        Map<IndexField, Long> tokenSums = new EnumMap<>(IndexField.class);
        Map<IndexField, Map<String, Integer>> fieldDfs = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            tokenSums.put(field, 0L);
            fieldDfs.put(field, new HashMap<>());
        }
        Map<String, Integer> anyFieldDfs = new HashMap<>();

        try {
            for (SearchableSegment segment : segments) {
                totalDocs += segment.liveDocCount();
                for (IndexField field : IndexField.values()) {
                    tokenSums.merge(field, segment.fieldTokenSum(field), Long::sum);
                }
                for (String term : queryTerms) {
                    BitSet docsWithTermInAnyField = new BitSet();
                    for (IndexField field : IndexField.values()) {
                        Optional<PostingsCursor> cursorOpt = segment.liveCursor(field, term);
                        if (cursorOpt.isPresent()) {
                            PostingsCursor cursor = cursorOpt.get();
                            int count = 0;
                            int docId;
                            while ((docId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
                                docsWithTermInAnyField.set(docId);
                                count++;
                            }
                            if (count > 0) {
                                fieldDfs.get(field).merge(term, count, Integer::sum);
                            }
                        }
                    }
                    if (!docsWithTermInAnyField.isEmpty()) {
                        anyFieldDfs.merge(term, docsWithTermInAnyField.cardinality(), Integer::sum);
                    }
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to collect global corpus stats from segments", ex);
        }
        return new ShardCorpusStats(totalDocs, tokenSums, fieldDfs, anyFieldDfs);
    }

    public static GlobalCorpusStats fromSegments(
            List<? extends SearchableSegment> segments,
            Set<String> queryTerms
    ) {
        return merge(List.of(collectShardStats(segments, queryTerms)));
    }

    public int totalDocuments() {
        return totalDocuments;
    }

    public double averageFieldLength(IndexField field) {
        return avgFieldLengths.getOrDefault(field, 0.0);
    }

    public int docFreq(IndexField field, String term) {
        return fieldTermDocFreqs.getOrDefault(field, Map.of()).getOrDefault(term, 0);
    }

    public int anyFieldDocFreq(String term) {
        return anyFieldTermDocFreqs.getOrDefault(term, 0);
    }
}
