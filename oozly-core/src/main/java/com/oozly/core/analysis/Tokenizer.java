package com.oozly.core.analysis;

import java.util.List;

/**
 * Splits normalized text into indexed tokens with sequential positions.
 */
@FunctionalInterface
public interface Tokenizer {

    List<AnalyzedToken> tokenize(String normalizedText);
}
