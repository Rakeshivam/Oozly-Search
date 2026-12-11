package com.oozly.ranking.service;

import com.oozly.contracts.search.DistributedSearchContracts;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalRankingMergeServiceTest {

    private final GlobalRankingMergeService mergeService = new GlobalRankingMergeService();

    @Test
    void shouldDeduplicateAndMergeTopKGloballyAcrossShards() {
        List<DistributedSearchContracts.CandidateHitDto> candidates = List.of(
                new DistributedSearchContracts.CandidateHitDto(0, "r0", "d1", 2.1, "Doc 1", "s1", null),
                new DistributedSearchContracts.CandidateHitDto(1, "r1", "d2", 5.4, "Doc 2", "s2", null),
                new DistributedSearchContracts.CandidateHitDto(2, "r2", "d3", 3.8, "Doc 3", "s3", null),
                new DistributedSearchContracts.CandidateHitDto(1, "r1b", "d2", 5.4, "Doc 2", "s2", null)
        );

        List<DistributedSearchContracts.CandidateHitDto> top2 = mergeService.mergeTopK(
                new DistributedSearchContracts.RankMergeRequest("q1", 2, candidates));

        assertThat(top2).extracting(DistributedSearchContracts.CandidateHitDto::docId)
                .containsExactly("d2", "d3");
    }
}
