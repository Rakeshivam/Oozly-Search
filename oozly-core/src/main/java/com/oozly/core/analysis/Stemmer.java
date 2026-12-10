package com.oozly.core.analysis;

/**
 * Pluggable stemming interface for reducing inflected terms to canonical roots.
 */
@FunctionalInterface
public interface Stemmer {

    String stem(String lowercasedTerm);

    static Stemmer identity() {
        return term -> term;
    }
}
