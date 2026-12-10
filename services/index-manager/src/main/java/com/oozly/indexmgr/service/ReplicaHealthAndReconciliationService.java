package com.oozly.indexmgr.service;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.indexmgr.IndexManagerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tracks shard replicas, executes active health probes, marks failed replicas UNHEALTHY,
 * and triggers lag reconciliation when healthy replicas trail committed shard generations.
 */
@Service
public class ReplicaHealthAndReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReplicaHealthAndReconciliationService.class);

    private final JdbcTemplate jdbc;
    private final RestClient restClient;
    private final IndexManagerProperties properties;
    private final Clock clock;

    public ReplicaHealthAndReconciliationService(
            JdbcTemplate jdbc,
            RestClient restClient,
            IndexManagerProperties properties,
            Clock clock
    ) {
        this.jdbc = jdbc;
        this.restClient = restClient;
        this.properties = properties;
        this.clock = clock;
    }

    public void registerOrHeartbeat(DistributedSearchContracts.ReplicaRegistrationRequest req) {
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO indexmgr.replica_registry
                    (replica_id, shard_id, base_url, loaded_generation, status, last_heartbeat_at, last_error)
                VALUES (?, ?, ?, ?, 'HEALTHY', ?, NULL)
                ON CONFLICT (replica_id) DO UPDATE SET
                    shard_id = EXCLUDED.shard_id,
                    base_url = EXCLUDED.base_url,
                    loaded_generation = EXCLUDED.loaded_generation,
                    status = 'HEALTHY',
                    last_heartbeat_at = EXCLUDED.last_heartbeat_at,
                    last_error = NULL
                """, req.replicaId(), req.shardId(), req.baseUrl(), req.loadedGeneration(), now);
    }

    @Scheduled(fixedDelayString = "${oozly.indexmgr.health-check-interval:5s}")
    public void probeAndReconcileReplicas() {
        Instant now = clock.instant();
        OffsetDateTime nowUtc = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

        Map<Integer, Long> committedGens = loadCommittedGenerations();
        List<ReplicaRow> replicas = jdbc.query("""
                SELECT replica_id, shard_id, base_url, loaded_generation, status, last_heartbeat_at
                FROM indexmgr.replica_registry
                """, (rs, rowNum) -> new ReplicaRow(
                rs.getString("replica_id"),
                rs.getInt("shard_id"),
                rs.getString("base_url"),
                rs.getLong("loaded_generation"),
                rs.getString("status"),
                rs.getObject("last_heartbeat_at", OffsetDateTime.class).toInstant()
        ));

        for (ReplicaRow replica : replicas) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> health = restClient.get()
                        .uri(replica.baseUrl() + "/internal/shards/{shardId}/health", replica.shardId())
                        .retrieve()
                        .body(Map.class);

                long reportedGen = health != null && health.get("loadedGeneration") instanceof Number n
                        ? n.longValue() : replica.loadedGeneration();

                jdbc.update("""
                        UPDATE indexmgr.replica_registry
                        SET status = 'HEALTHY', loaded_generation = ?, last_heartbeat_at = ?, last_error = NULL
                        WHERE replica_id = ?
                        """, reportedGen, nowUtc, replica.replicaId());

                long targetGen = committedGens.getOrDefault(replica.shardId(), 0L);
                if (reportedGen < targetGen) {
                    triggerReplicaSync(replica, targetGen, nowUtc);
                }
            } catch (Exception ex) {
                log.warn("Replica health probe failed for {} (shard {}): {}",
                        replica.replicaId(), replica.shardId(), ex.getMessage());
                jdbc.update("""
                        UPDATE indexmgr.replica_registry
                        SET status = 'UNHEALTHY', last_error = ?
                        WHERE replica_id = ?
                        """, ex.getMessage(), replica.replicaId());
                if ("HEALTHY".equals(replica.status())) {
                    logReconciliation(replica.shardId(), replica.replicaId(), "REPLICA_MARKED_UNHEALTHY",
                            ex.getMessage(), nowUtc);
                }
            }
        }
    }

    public DistributedSearchContracts.ClusterShardRoutesResponse getHealthyClusterRoutes() {
        Map<Integer, Long> committedGens = loadCommittedGenerations();
        Map<Integer, List<DistributedSearchContracts.ReplicaEndpointInfo>> byShard = new LinkedHashMap<>();
        for (int s = 0; s < properties.logicalShards(); s++) {
            byShard.put(s, new ArrayList<>());
        }

        List<DistributedSearchContracts.ReplicaEndpointInfo> healthy = jdbc.query("""
                SELECT replica_id, shard_id, base_url, loaded_generation, status
                FROM indexmgr.replica_registry
                WHERE status = 'HEALTHY'
                ORDER BY shard_id ASC, loaded_generation DESC, replica_id ASC
                """, (rs, rowNum) -> new DistributedSearchContracts.ReplicaEndpointInfo(
                rs.getString("replica_id"),
                rs.getInt("shard_id"),
                rs.getString("base_url"),
                rs.getLong("loaded_generation"),
                rs.getString("status")
        ));

        for (DistributedSearchContracts.ReplicaEndpointInfo info : healthy) {
            byShard.computeIfAbsent(info.shardId(), ignored -> new ArrayList<>()).add(info);
        }
        return new DistributedSearchContracts.ClusterShardRoutesResponse(byShard, committedGens);
    }

    public Map<Integer, Long> loadCommittedGenerations() {
        Map<Integer, Long> result = new LinkedHashMap<>();
        jdbc.query("SELECT shard_id, current_generation FROM indexmgr.shard_current_generation ORDER BY shard_id ASC",
                rs -> {
                    result.put(rs.getInt("shard_id"), rs.getLong("current_generation"));
                });
        return result;
    }

    public List<ReplicaStatusInfo> listAllReplicas() {
        return jdbc.query("""
                SELECT replica_id, shard_id, base_url, loaded_generation, status, last_heartbeat_at, last_error
                FROM indexmgr.replica_registry
                ORDER BY shard_id ASC, replica_id ASC
                """, (rs, rowNum) -> {
            OffsetDateTime hb = rs.getObject("last_heartbeat_at", OffsetDateTime.class);
            return new ReplicaStatusInfo(
                    rs.getString("replica_id"),
                    rs.getInt("shard_id"),
                    rs.getString("base_url"),
                    rs.getLong("loaded_generation"),
                    rs.getString("status"),
                    hb != null ? hb.toInstant() : null,
                    rs.getString("last_error")
            );
        });
    }

    public List<ReconciliationEntry> listRecentReconciliations(int limit) {
        return jdbc.query("""
                SELECT id, shard_id, replica_id, action, details, created_at
                FROM indexmgr.reconciliation_log
                ORDER BY created_at DESC
                LIMIT ?
                """, (rs, rowNum) -> {
            OffsetDateTime created = rs.getObject("created_at", OffsetDateTime.class);
            return new ReconciliationEntry(
                    rs.getObject("id", UUID.class),
                    rs.getInt("shard_id"),
                    rs.getString("replica_id"),
                    rs.getString("action"),
                    rs.getString("details"),
                    created != null ? created.toInstant() : null
            );
        }, Math.max(1, Math.min(100, limit)));
    }

    private void triggerReplicaSync(ReplicaRow replica, long targetGen, OffsetDateTime nowUtc) {
        try {
            restClient.post()
                    .uri(replica.baseUrl() + "/internal/shards/{shardId}/sync", replica.shardId())
                    .retrieve()
                    .toBodilessEntity();
            logReconciliation(replica.shardId(), replica.replicaId(), "TRIGGERED_CATCHUP_SYNC",
                    "Target generation " + targetGen, nowUtc);
        } catch (Exception ex) {
            log.debug("Catch-up sync trigger failed for {}: {}", replica.replicaId(), ex.getMessage());
        }
    }

    private void logReconciliation(
            int shardId,
            String replicaId,
            String action,
            String details,
            OffsetDateTime createdAt
    ) {
        jdbc.update("""
                INSERT INTO indexmgr.reconciliation_log (id, shard_id, replica_id, action, details, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), shardId, replicaId, action, details, createdAt);
    }

    private record ReplicaRow(
            String replicaId,
            int shardId,
            String baseUrl,
            long loadedGeneration,
            String status,
            Instant lastHeartbeatAt
    ) {
    }

    public record ReplicaStatusInfo(
            String replicaId,
            int shardId,
            String baseUrl,
            long loadedGeneration,
            String status,
            Instant lastHeartbeatAt,
            String lastError
    ) {
    }

    public record ReconciliationEntry(
            UUID id,
            int shardId,
            String replicaId,
            String action,
            String details,
            Instant createdAt
    ) {
    }
}
