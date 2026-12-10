package com.oozly.core.search;

/**
 * Pluggable relevance scoring function for term and phrase matches.
 */
public interface Similarity {

    double idf(int docCount, int docFreq);

    double score(int termFreq, int docLength, double avgDocLength, int docCount, int docFreq);
}
