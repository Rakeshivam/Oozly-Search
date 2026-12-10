package com.oozly.core.analysis;

import java.util.Locale;
import java.util.Set;

/**
 * Filters high-frequency stopwords in O(1) expected time per token.
 */
public final class StopwordFilter {

    private static final Set<String> DEFAULT_ENGLISH_STOPWORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "but", "by",
            "for", "if", "in", "into", "is", "it", "no", "not", "of",
            "on", "or", "such", "that", "the", "their", "then", "there",
            "these", "they", "this", "to", "was", "will", "with"
    );

    private final Set<String> stopwords;

    public StopwordFilter(Set<String> stopwords) {
        this.stopwords = stopwords == null ? Set.of() : stopwords.stream()
                .map(s -> s.toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public static StopwordFilter defaultEnglish() {
        return new StopwordFilter(DEFAULT_ENGLISH_STOPWORDS);
    }

    public static StopwordFilter none() {
        return new StopwordFilter(Set.of());
    }

    public boolean isStopword(String lowercasedTerm) {
        return !stopwords.isEmpty() && stopwords.contains(lowercasedTerm);
    }

    public Set<String> stopwords() {
        return stopwords;
    }
}
