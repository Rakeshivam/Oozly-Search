package com.oozly.core.analysis;

/**
 * Deterministic lightweight English suffix stemmer for common inflections.
 * Time complexity: O(1) bounded string suffix checks per token.
 */
public final class BasicEnglishStemmer implements Stemmer {

    @Override
    public String stem(String term) {
        if (term == null || term.length() <= 3) {
            return term;
        }
        String s = term;

        if (s.endsWith("ies") && s.length() > 4) {
            return s.substring(0, s.length() - 3) + "y";
        }
        if (s.endsWith("sses") && s.length() > 5) {
            return s.substring(0, s.length() - 2);
        }
        if (s.endsWith("s") && !s.endsWith("ss") && !s.endsWith("us") && !s.endsWith("is") && s.length() > 3) {
            s = s.substring(0, s.length() - 1);
        }

        if (s.endsWith("ing") && s.length() > 5) {
            String base = s.substring(0, s.length() - 3);
            if (hasDoubleConsonantEnding(base)) {
                return base.substring(0, base.length() - 1);
            }
            return base;
        }
        if (s.endsWith("ed") && s.length() > 4) {
            String base = s.substring(0, s.length() - 2);
            if (hasDoubleConsonantEnding(base)) {
                return base.substring(0, base.length() - 1);
            }
            return base;
        }
        if (s.endsWith("ly") && s.length() > 4) {
            return s.substring(0, s.length() - 2);
        }
        return s;
    }

    private static boolean hasDoubleConsonantEnding(String base) {
        int len = base.length();
        if (len < 2) {
            return false;
        }
        char last = base.charAt(len - 1);
        char prev = base.charAt(len - 2);
        return last == prev && !isVowel(last) && last != 'l' && last != 's' && last != 'z';
    }

    private static boolean isVowel(char c) {
        return c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u';
    }
}
