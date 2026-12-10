package com.oozly.docproc.core.text;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Performs NFC Unicode normalization, removes invisible control/zero-width characters,
 * and collapses irregular whitespace cleanly.
 */
public final class UnicodeNormalizer {

    private static final Pattern ZERO_WIDTH_OR_CONTROL = Pattern.compile("[\\u200B-\\u200D\\uFEFF\\u00AD\\p{Cc}&&[^\\n\\t]]");
    private static final Pattern HORIZONTAL_WHITESPACE = Pattern.compile("[\\t\\x0B\\f\\r \\u00A0\\u2000-\\u200A\\u202F\\u205F\\u3000]+");
    private static final Pattern EXCESS_NEWLINES = Pattern.compile("\\n{3,}");

    private UnicodeNormalizer() {
    }

    public static String normalizeInline(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String nfc = Normalizer.normalize(input, Normalizer.Form.NFC);
        String cleaned = ZERO_WIDTH_OR_CONTROL.matcher(nfc).replaceAll("");
        return HORIZONTAL_WHITESPACE.matcher(cleaned.replace('\n', ' ')).replaceAll(" ").trim();
    }

    public static String normalizeBlock(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String nfc = Normalizer.normalize(input, Normalizer.Form.NFC);
        String cleaned = ZERO_WIDTH_OR_CONTROL.matcher(nfc).replaceAll("");
        String[] rawLines = cleaned.split("\\r?\\n");
        StringBuilder out = new StringBuilder();
        for (String rawLine : rawLines) {
            String line = HORIZONTAL_WHITESPACE.matcher(rawLine).replaceAll(" ").trim();
            if (!line.isEmpty()) {
                if (!out.isEmpty()) {
                    out.append('\n');
                }
                out.append(line);
            }
        }
        return EXCESS_NEWLINES.matcher(out.toString()).replaceAll("\n\n").trim();
    }
}
