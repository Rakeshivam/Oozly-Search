package com.oozly.core.search;

import java.util.List;

/**
 * Paginated/Top-K search outcome with total hit count and execution timing.
 */
public record SearchResult(
        List<SearchHit> hits,
        long totalHits,
        long tookNanos
) {

    public SearchResult {
        hits = hits == null ? List.of() : List.copyOf(hits);
    }
}
