package com.oozly.core.eval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Standard IR evaluation metrics: Precision@K, Recall@K, MRR, and NDCG@K.
 */
public final class EvaluationMetrics {

    private static final double LN_2 = Math.log(2.0);

    private EvaluationMetrics() {
    }

    public static double precisionAtK(
            List<String> rankedDocIds,
            Map<String, Integer> judgments,
            int k,
            int binaryThreshold
    ) {
        if (k <= 0 || rankedDocIds == null || rankedDocIds.isEmpty()) {
            return 0.0;
        }
        int limit = Math.min(k, rankedDocIds.size());
        int relevantFound = 0;
        for (int i = 0; i < limit; i++) {
            int rel = judgments.getOrDefault(rankedDocIds.get(i), 0);
            if (rel >= binaryThreshold) {
                relevantFound++;
            }
        }
        return (double) relevantFound / k;
    }

    public static double recallAtK(
            List<String> rankedDocIds,
            Map<String, Integer> judgments,
            int k,
            int binaryThreshold
    ) {
        if (k <= 0 || judgments == null || judgments.isEmpty()) {
            return 0.0;
        }
        int totalRelevant = 0;
        for (int rel : judgments.values()) {
            if (rel >= binaryThreshold) {
                totalRelevant++;
            }
        }
        if (totalRelevant == 0) {
            return 0.0;
        }
        int limit = Math.min(k, rankedDocIds != null ? rankedDocIds.size() : 0);
        int relevantFound = 0;
        for (int i = 0; i < limit; i++) {
            int rel = judgments.getOrDefault(rankedDocIds.get(i), 0);
            if (rel >= binaryThreshold) {
                relevantFound++;
            }
        }
        return (double) relevantFound / totalRelevant;
    }

    public static double reciprocalRank(
            List<String> rankedDocIds,
            Map<String, Integer> judgments,
            int binaryThreshold
    ) {
        if (rankedDocIds == null || judgments == null) {
            return 0.0;
        }
        for (int i = 0; i < rankedDocIds.size(); i++) {
            int rel = judgments.getOrDefault(rankedDocIds.get(i), 0);
            if (rel >= binaryThreshold) {
                return 1.0 / (i + 1);
            }
        }
        return 0.0;
    }

    public static double ndcgAtK(
            List<String> rankedDocIds,
            Map<String, Integer> judgments,
            int k
    ) {
        if (k <= 0 || judgments == null || judgments.isEmpty()) {
            return 0.0;
        }
        double dcg = 0.0;
        int limit = Math.min(k, rankedDocIds != null ? rankedDocIds.size() : 0);
        for (int i = 0; i < limit; i++) {
            int rel = judgments.getOrDefault(rankedDocIds.get(i), 0);
            if (rel > 0) {
                dcg += (Math.pow(2.0, rel) - 1.0) / log2(i + 2);
            }
        }

        List<Integer> idealGrades = new ArrayList<>();
        for (int rel : judgments.values()) {
            if (rel > 0) {
                idealGrades.add(rel);
            }
        }
        idealGrades.sort(Comparator.reverseOrder());

        double idcg = 0.0;
        int idealLimit = Math.min(k, idealGrades.size());
        for (int i = 0; i < idealLimit; i++) {
            idcg += (Math.pow(2.0, idealGrades.get(i)) - 1.0) / log2(i + 2);
        }
        return idcg <= 0.0 ? 0.0 : dcg / idcg;
    }

    private static double log2(int value) {
        return Math.log(value) / LN_2;
    }
}
