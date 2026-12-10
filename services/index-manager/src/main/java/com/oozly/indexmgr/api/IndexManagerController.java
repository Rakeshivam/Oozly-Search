package com.oozly.indexmgr.api;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.indexmgr.service.ManifestCoordinatorService;
import com.oozly.indexmgr.service.ReplicaHealthAndReconciliationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
public class IndexManagerController {

    private final ManifestCoordinatorService manifestService;
    private final ReplicaHealthAndReconciliationService replicaService;

    public IndexManagerController(
            ManifestCoordinatorService manifestService,
            ReplicaHealthAndReconciliationService replicaService
    ) {
        this.manifestService = manifestService;
        this.replicaService = replicaService;
    }

    @PostMapping("/internal/cluster/replicas/register")
    public ResponseEntity<Map<String, Object>> registerReplica(
            @RequestBody DistributedSearchContracts.ReplicaRegistrationRequest req) {
        replicaService.registerOrHeartbeat(req);
        return ResponseEntity.ok(Map.of("registered", true, "replicaId", req.replicaId()));
    }

    @GetMapping("/internal/cluster/routes")
    public ResponseEntity<DistributedSearchContracts.ClusterShardRoutesResponse> clusterRoutes() {
        return ResponseEntity.ok(replicaService.getHealthyClusterRoutes());
    }

    @GetMapping("/internal/shards/{shardId}/manifest")
    public ResponseEntity<ManifestCoordinatorService.ShardManifestDocument> latestManifest(@PathVariable int shardId)
            throws Exception {
        return manifestService.latestManifest(shardId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/api/v1/admin/reconcile/shard/{shardId}")
    public ResponseEntity<Map<String, Object>> triggerReconcile(
            @PathVariable int shardId,
            @RequestParam(defaultValue = "0") long targetGeneration,
            @RequestParam(defaultValue = "manual-reconcile") String reason
    ) {
        manifestService.requestShardReplay(shardId, targetGeneration, reason);
        replicaService.probeAndReconcileReplicas();
        return ResponseEntity.ok(Map.of("reconcileRequested", true, "shardId", shardId));
    }

    @GetMapping("/api/v1/admin/cluster/overview")
    public ResponseEntity<ClusterOverviewResponse> clusterOverview() {
        return ResponseEntity.ok(new ClusterOverviewResponse(
                replicaService.loadCommittedGenerations(),
                manifestService.listLatestShardManifests(),
                manifestService.listRecentGenerations(30),
                replicaService.listAllReplicas(),
                replicaService.listRecentReconciliations(30),
                Instant.now()
        ));
    }

    public record ClusterOverviewResponse(
            Map<Integer, Long> committedGenerationsByShard,
            List<ManifestCoordinatorService.ShardManifestDocument> latestManifests,
            List<ManifestCoordinatorService.ShardManifestDocument> recentGenerations,
            List<ReplicaHealthAndReconciliationService.ReplicaStatusInfo> replicas,
            List<ReplicaHealthAndReconciliationService.ReconciliationEntry> recentReconciliations,
            Instant collectedAt
    ) {
    }
}
