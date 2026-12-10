package com.oozly.core.analysis;

import com.oozly.core.model.IndexField;

import java.util.List;

/**
 * Deterministic text analysis contract applied identically at index time and query time.
 */
@FunctionalInterface
public interface TextAnalyzer {

    List<AnalyzedToken> analyze(IndexField field, String text);

    default List<AnalyzedToken> analyze(String text) {
        return analyze(IndexField.BODY, text);
    }
}
