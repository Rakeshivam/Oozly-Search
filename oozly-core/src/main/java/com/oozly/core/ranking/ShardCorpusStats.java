package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;

import java.util.Map;

/**
 * Serializable per-shard corpus statistics exchanged during distributed query planning
 * so the coordinator can assemble exact GlobalCorpusStats across all shards.
 */
public record ShardCorpusStats(
        int liveDocCount,
        Map<IndexField, Long> fieldTokenSums,
        Map<IndexField, Map<String, Integer>> fieldTermDocFreqs,
        Map<String, Integer> anyFieldTermDocFreqs
) {

    public ShardCorpusStats {
        fieldTokenSums = fieldTokenSums == null ? Map.of() : Map.copyOf(fieldTokenSums);
        fieldTermDocFreqs = fieldTermDocFreqs == null ? Map.of() : Map.copyOf(fieldTermDocFreqs);
        anyFieldTermDocFreqs = anyFieldTermDocFreqs == null ? Map.of() : Map.copyOf(anyFieldTermDocFreqs);
    }
}
