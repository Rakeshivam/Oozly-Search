package com.oozly.core.search;

/**
 * Okapi BM25 scoring implementation.
 * Defaults: k1 = 1.2 (term frequency saturation), b = 0.75 (document length normalization).
 */
public final class BM25Similarity implements Similarity {

    private final double k1;
    private final double b;

    public BM25Similarity() {
        this(1.2, 0.75);
    }

    public BM25Similarity(double k1, double b) {
        if (k1 < 0.0) {
            throw new IllegalArgumentException("k1 must be >= 0");
        }
        if (b < 0.0 || b > 1.0) {
            throw new IllegalArgumentException("b must be in [0, 1]");
        }
        this.k1 = k1;
        this.b = b;
    }

    @Override
    public double idf(int docCount, int docFreq) {
        if (docCount <= 0 || docFreq <= 0) {
            return 0.0;
        }
        return Math.log(1.0 + (docCount - docFreq + 0.5) / (docFreq + 0.5));
    }

    @Override
    public double score(int termFreq, int docLength, double avgDocLength, int docCount, int docFreq) {
        if (termFreq <= 0 || docCount <= 0 || docFreq <= 0) {
            return 0.0;
        }
        double idfVal = idf(docCount, docFreq);
        double safeAvgDl = avgDocLength > 0.0 ? avgDocLength : 1.0;
        double norm = 1.0 - b + b * (docLength / safeAvgDl);
        double numerator = termFreq * (k1 + 1.0);
        double denominator = termFreq + k1 * norm;
        return denominator <= 0.0 ? 0.0 : idfVal * (numerator / denominator);
    }

    public double scoreWithPrecomputedIdf(int termFreq, int docLength, double avgDocLength, double idfSum) {
        if (termFreq <= 0 || idfSum <= 0.0) {
            return 0.0;
        }
        double safeAvgDl = avgDocLength > 0.0 ? avgDocLength : 1.0;
        double norm = 1.0 - b + b * (docLength / safeAvgDl);
        double numerator = termFreq * (k1 + 1.0);
        double denominator = termFreq + k1 * norm;
        return denominator <= 0.0 ? 0.0 : idfSum * (numerator / denominator);
    }

    public double k1() {
        return k1;
    }

    public double b() {
        return b;
    }
}
