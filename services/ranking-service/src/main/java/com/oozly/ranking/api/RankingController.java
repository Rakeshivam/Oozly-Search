package com.oozly.ranking.api;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.ranking.service.GlobalRankingMergeService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/internal")
public class RankingController {

    private final GlobalRankingMergeService mergeService;

    public RankingController(GlobalRankingMergeService mergeService) {
        this.mergeService = mergeService;
    }

    @PostMapping("/rank")
    public ResponseEntity<List<DistributedSearchContracts.CandidateHitDto>> rank(
            @RequestBody DistributedSearchContracts.RankMergeRequest request
    ) {
        return ResponseEntity.ok(mergeService.mergeTopK(request));
    }
}
