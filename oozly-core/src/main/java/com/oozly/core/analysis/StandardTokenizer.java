package com.oozly.core.analysis;

import java.util.ArrayList;
import java.util.List;

/**
 * Single-pass Unicode letter/digit tokenizer.
 * Time complexity: O(C), Space complexity: O(L) where C is char count and L is token count.
 */
public final class StandardTokenizer implements Tokenizer {

    @Override
    public List<AnalyzedToken> tokenize(String normalizedText) {
        if (normalizedText == null || normalizedText.isEmpty()) {
            return List.of();
        }
        List<AnalyzedToken> tokens = new ArrayList<>();
        int length = normalizedText.length();
        int tokenStart = -1;
        int position = 0;

        int i = 0;
        while (i < length) {
            int codePoint = normalizedText.codePointAt(i);
            int charCount = Character.charCount(codePoint);

            if (Character.isLetterOrDigit(codePoint)) {
                if (tokenStart == -1) {
                    tokenStart = i;
                }
            } else if (tokenStart != -1) {
                tokens.add(new AnalyzedToken(
                        normalizedText.substring(tokenStart, i),
                        position++,
                        tokenStart,
                        i
                ));
                tokenStart = -1;
            }
            i += charCount;
        }

        if (tokenStart != -1) {
            tokens.add(new AnalyzedToken(
                    normalizedText.substring(tokenStart, length),
                    position,
                    tokenStart,
                    length
            ));
        }
        return tokens;
    }
}
