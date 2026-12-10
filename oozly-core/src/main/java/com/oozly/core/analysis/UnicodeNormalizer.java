package com.oozly.core.analysis;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Applies NFC Unicode normalization and removes invisible control/zero-width characters.
 * Time complexity: O(C), Space complexity: O(C) where C is input length.
 */
public final class UnicodeNormalizer {

    private static final Pattern CONTROL_OR_ZERO_WIDTH =
            Pattern.compile("[\\u200B-\\u200D\\uFEFF\\u00AD\\p{Cc}&&[^\\n\\t]]");

    private UnicodeNormalizer() {
    }

    public static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String nfc = Normalizer.isNormalized(text, Normalizer.Form.NFC)
                ? text
                : Normalizer.normalize(text, Normalizer.Form.NFC);
        return CONTROL_OR_ZERO_WIDTH.matcher(nfc).replaceAll("");
    }
}
