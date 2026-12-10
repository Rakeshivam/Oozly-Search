package com.oozly.ranking.service;

import com.oozly.contracts.search.DistributedSearchContracts;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Deduplicates cross-shard candidate hits and performs O(M log K) Global Top-K merging
 * with deterministic docId tie-breaking.
 */
@Service
public class GlobalRankingMergeService {

    public List<DistributedSearchContracts.CandidateHitDto> mergeTopK(
            DistributedSearchContracts.RankMergeRequest request
    ) {
        if (request.topK() <= 0 || request.shardCandidates().isEmpty()) {
            return List.of();
        }

        // Deduplicate across shards keeping highest score per docId.
        Map<String, DistributedSearchContracts.CandidateHitDto> deduped = new LinkedHashMap<>();
        for (DistributedSearchContracts.CandidateHitDto hit : request.shardCandidates()) {
            deduped.merge(hit.docId(), hit, (existing, incoming) ->
                    incoming.score() > existing.score() ? incoming : existing);
        }

        Comparator<DistributedSearchContracts.CandidateHitDto> minHeapOrder = Comparator
                .comparingDouble(DistributedSearchContracts.CandidateHitDto::score)
                .thenComparing(DistributedSearchContracts.CandidateHitDto::docId, Comparator.reverseOrder());

        PriorityQueue<DistributedSearchContracts.CandidateHitDto> minHeap =
                new PriorityQueue<>(Math.min(request.topK(), deduped.size()) + 1, minHeapOrder);

        for (DistributedSearchContracts.CandidateHitDto hit : deduped.values()) {
            if (minHeap.size() < request.topK()) {
                minHeap.offer(hit);
            } else if (minHeapOrder.compare(hit, minHeap.peek()) > 0) {
                minHeap.poll();
                minHeap.offer(hit);
            }
        }

        List<DistributedSearchContracts.CandidateHitDto> result = new ArrayList<>(minHeap.size());
        while (!minHeap.isEmpty()) {
            result.add(minHeap.poll());
        }
        Collections.reverse(result);
        return result;
    }
}
