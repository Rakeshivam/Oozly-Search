package com.oozly.core.ranking;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PageRank-inspired power-iteration link graph analyzer supporting dangling-node mass redistribution,
 * self-loop removal, parallel-edge deduplication, and explicit convergence bounds.
 */
public final class PageRankAnalyzer {

    public GraphAuthorityResult compute(
            Set<String> allDocIds,
            Map<String, List<String>> rawOutlinks,
            double dampingFactor,
            int maxIterations,
            double epsilon
    ) {
        if (dampingFactor <= 0.0 || dampingFactor >= 1.0) {
            throw new IllegalArgumentException("dampingFactor must be in (0, 1): " + dampingFactor);
        }
        if (maxIterations <= 0) {
            throw new IllegalArgumentException("maxIterations must be > 0");
        }
        if (allDocIds == null || allDocIds.isEmpty()) {
            return new GraphAuthorityResult(Map.of(), Map.of(), 0, 0.0);
        }

        List<String> nodes = new ArrayList<>(allDocIds);
        Collections.sort(nodes);
        int n = nodes.size();
        Map<String, Integer> idToIndex = new HashMap<>(n);
        for (int i = 0; i < n; i++) {
            idToIndex.put(nodes.get(i), i);
        }

        @SuppressWarnings("unchecked")
        List<Integer>[] outEdges = new List[n];
        int[] inDegrees = new int[n];
        for (int i = 0; i < n; i++) {
            outEdges[i] = new ArrayList<>();
        }

        if (rawOutlinks != null) {
            for (Map.Entry<String, List<String>> entry : rawOutlinks.entrySet()) {
                Integer srcIdx = idToIndex.get(entry.getKey());
                if (srcIdx == null || entry.getValue() == null) {
                    continue;
                }
                Set<Integer> uniqueTargets = new LinkedHashSet<>();
                for (String target : entry.getValue()) {
                    Integer dstIdx = idToIndex.get(target);
                    if (dstIdx != null && !dstIdx.equals(srcIdx)) {
                        uniqueTargets.add(dstIdx);
                    }
                }
                for (Integer dstIdx : uniqueTargets) {
                    outEdges[srcIdx].add(dstIdx);
                    inDegrees[dstIdx]++;
                }
            }
        }

        double[] rank = new double[n];
        double initial = 1.0 / n;
        for (int i = 0; i < n; i++) {
            rank[i] = initial;
        }

        double[] nextRank = new double[n];
        double teleport = (1.0 - dampingFactor) / n;
        int iterationsRun = 0;
        double lastDelta = Double.MAX_VALUE;

        for (int iter = 0; iter < maxIterations; iter++) {
            double danglingSum = 0.0;
            for (int i = 0; i < n; i++) {
                if (outEdges[i].isEmpty()) {
                    danglingSum += rank[i];
                }
            }
            double baseMass = teleport + dampingFactor * (danglingSum / n);
            for (int i = 0; i < n; i++) {
                nextRank[i] = baseMass;
            }

            for (int i = 0; i < n; i++) {
                List<Integer> targets = outEdges[i];
                if (!targets.isEmpty()) {
                    double share = dampingFactor * (rank[i] / targets.size());
                    for (int dst : targets) {
                        nextRank[dst] += share;
                    }
                }
            }

            double delta = 0.0;
            for (int i = 0; i < n; i++) {
                delta += Math.abs(nextRank[i] - rank[i]);
                rank[i] = nextRank[i];
            }
            iterationsRun = iter + 1;
            lastDelta = delta;
            if (delta <= epsilon) {
                break;
            }
        }

        Map<String, Double> pageRankMap = new HashMap<>(n);
        Map<String, Integer> inDegreeMap = new HashMap<>(n);
        for (int i = 0; i < n; i++) {
            pageRankMap.put(nodes.get(i), rank[i]);
            inDegreeMap.put(nodes.get(i), inDegrees[i]);
        }
        return new GraphAuthorityResult(pageRankMap, inDegreeMap, iterationsRun, lastDelta);
    }

    public record GraphAuthorityResult(
            Map<String, Double> pageRankScores,
            Map<String, Integer> inDegrees,
            int iterationsRun,
            double finalDelta
    ) {
    }
}
