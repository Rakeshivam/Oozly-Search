package com.oozly.shard.api;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.shard.service.QueryCancellationRegistry;
import com.oozly.shard.service.ShardReplicaService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/internal/shards")
public class ShardNodeController {

    private final ShardReplicaService replicaService;
    private final QueryCancellationRegistry cancellationRegistry;

    public ShardNodeController(
            ShardReplicaService replicaService,
            QueryCancellationRegistry cancellationRegistry
    ) {
        this.replicaService = replicaService;
        this.cancellationRegistry = cancellationRegistry;
    }

    @GetMapping("/{shardId}/health")
    public ResponseEntity<Map<String, Object>> health(@PathVariable int shardId) {
        return ResponseEntity.ok(replicaService.shardHealth(shardId));
    }

    @PostMapping("/{shardId}/sync")
    public ResponseEntity<Map<String, Object>> sync(@PathVariable int shardId) throws Exception {
        long gen = replicaService.syncFromIndexManager(shardId);
        return ResponseEntity.ok(Map.of("shardId", shardId, "loadedGeneration", gen));
    }

    @PostMapping("/{shardId}/stats")
    public ResponseEntity<DistributedSearchContracts.ShardStatsResponse> collectStats(
            @PathVariable int shardId,
            @RequestBody DistributedSearchContracts.ShardStatsRequest request
    ) {
        return ResponseEntity.ok(replicaService.collectStats(shardId, request));
    }

    @PostMapping("/{shardId}/candidates")
    public ResponseEntity<DistributedSearchContracts.ShardCandidateResponse> candidates(
            @PathVariable int shardId,
            @RequestBody DistributedSearchContracts.ShardCandidateRequest request
    ) {
        return ResponseEntity.ok(replicaService.generateCandidates(shardId, request));
    }

    @PostMapping("/{shardId}/cancel/{queryId}")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable int shardId, @PathVariable String queryId) {
        cancellationRegistry.cancel(queryId);
        return ResponseEntity.ok(Map.of("cancelled", true, "shardId", shardId, "queryId", queryId));
    }

    @ExceptionHandler(QueryCancellationRegistry.QueryCancelledException.class)
    public ResponseEntity<Map<String, Object>> onCancelled(QueryCancellationRegistry.QueryCancelledException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("cancelled", true, "message", ex.getMessage()));
    }
}
