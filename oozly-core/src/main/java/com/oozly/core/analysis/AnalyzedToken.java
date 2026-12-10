package com.oozly.core.analysis;

/**
 * Token produced by analysis carrying its zero-based sequential position and source offsets.
 */
public record AnalyzedToken(
        String term,
        int position,
        int startOffset,
        int endOffset
) {
}
