package com.oozly.core.search;

import com.oozly.core.ranking.SearchExplanation;

/**
 * Single ranked search result returned by QueryExecutor or RankedSearchEngine.
 */
public record SearchHit(
        String docId,
        double score,
        String title,
        String snippet,
        SearchExplanation explanation
) {

    public SearchHit(String docId, double score, String title, String snippet) {
        this(docId, score, title, snippet, null);
    }
}
