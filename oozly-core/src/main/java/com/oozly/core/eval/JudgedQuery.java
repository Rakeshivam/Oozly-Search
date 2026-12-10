package com.oozly.core.eval;

import java.util.Map;

/**
 * Query paired with manually judged graded relevance labels (0=irrelevant .. 3=perfect).
 */
public record JudgedQuery(
        String queryId,
        String queryText,
        Map<String, Integer> gradedJudgments
) {

    public JudgedQuery {
        gradedJudgments = gradedJudgments == null ? Map.of() : Map.copyOf(gradedJudgments);
    }
}
