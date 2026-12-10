package com.oozly.indexmgr.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.IndexGenerationPublishedEvent;
import com.oozly.contracts.events.IndexReplayRequestEvent;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.events.SegmentBuiltEvent;
import com.oozly.indexmgr.IndexManagerProperties;
import com.oozly.infra.jdbc.OutboxInboxJdbcHelper;
import com.oozly.infra.minio.MinioObjectHelper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Owns atomic shard manifest commits using PostgreSQL optimistic CAS + MinIO immutable JSON
 * manifests + Transactional Outbox generation publication events.
 */
@Service
public class ManifestCoordinatorService {

    public static final String CONSUMER_GROUP = "index-manager-cg";
    private static final TypeReference<List<ManifestSegmentItem>> SEGMENTS_LIST_TYPE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final OutboxInboxJdbcHelper outboxInbox;
    private final MinioObjectHelper minio;
    private final ObjectMapper objectMapper;
    private final IndexManagerProperties properties;
    private final Clock clock;

    public ManifestCoordinatorService(
            JdbcTemplate jdbc,
            OutboxInboxJdbcHelper outboxInbox,
            MinioObjectHelper minio,
            ObjectMapper objectMapper,
            IndexManagerProperties properties,
            Clock clock
    ) {
        this.jdbc = jdbc;
        this.outboxInbox = outboxInbox;
        this.minio = minio;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public Optional<IndexGenerationPublishedEvent> publishBuiltSegment(SegmentBuiltEvent event) throws Exception {
        Instant now = clock.instant();
        if (!outboxInbox.markInboxProcessed(CONSUMER_GROUP, event.eventId(), now)) {
            return Optional.empty();
        }

        // Verify all immutable segment files exist in MinIO before promoting any generation.
        for (String file : event.segmentFiles()) {
            String key = event.minioSegmentPrefix() + "/" + file;
            if (!minio.exists(key)) {
                throw new IllegalStateException("Segment file missing in MinIO before publish: " + key);
            }
        }

        jdbc.update("""
                INSERT INTO indexmgr.shard_current_generation (shard_id, current_generation)
                VALUES (?, 0)
                ON CONFLICT (shard_id) DO NOTHING
                """, event.shardId());

        Long currentGen = jdbc.queryForObject("""
                SELECT current_generation
                FROM indexmgr.shard_current_generation
                WHERE shard_id = ?
                FOR UPDATE
                """, Long.class, event.shardId());
        long expectedGen = currentGen != null ? currentGen : 0L;

        List<ManifestSegmentItem> segments = loadSegmentsForGeneration(event.shardId(), expectedGen);
        boolean alreadyIncluded = segments.stream().anyMatch(s -> s.segmentId().equals(event.segmentId()));
        if (alreadyIncluded) {
            return Optional.empty();
        }

        List<ManifestSegmentItem> nextSegments = new ArrayList<>(segments);
        nextSegments.add(new ManifestSegmentItem(event.segmentId(), event.docCount(), event.minioSegmentPrefix()));

        long nextGen = expectedGen + 1L;
        int totalDocs = nextSegments.stream().mapToInt(ManifestSegmentItem::docCount).sum();
        String manifestKey = String.format("shards/%d/manifests/manifest-v%08d.json", event.shardId(), nextGen);

        ShardManifestDocument manifestDoc = new ShardManifestDocument(
                event.shardId(), nextGen, totalDocs, nextSegments, now);
        minio.putUtf8String(manifestKey, objectMapper.writeValueAsString(manifestDoc), "application/json");

        String segmentsJson = objectMapper.writeValueAsString(nextSegments);
        int casUpdated = jdbc.update("""
                UPDATE indexmgr.shard_current_generation
                SET current_generation = ?, updated_at = ?
                WHERE shard_id = ? AND current_generation = ?
                """, nextGen, utc(now), event.shardId(), expectedGen);
        if (casUpdated == 0) {
            throw new IllegalStateException("Optimistic CAS conflict publishing generation for shard " + event.shardId());
        }

        jdbc.update("""
                INSERT INTO indexmgr.shard_manifests
                    (shard_id, generation, manifest_minio_key, segments_json, total_live_docs, published_at)
                VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?)
                """, event.shardId(), nextGen, manifestKey, segmentsJson, totalDocs, utc(now));

        List<String> activeIds = nextSegments.stream().map(ManifestSegmentItem::segmentId).toList();
        IndexGenerationPublishedEvent published = new IndexGenerationPublishedEvent(
                UUID.randomUUID().toString(),
                event.shardId(),
                nextGen,
                manifestKey,
                activeIds,
                totalDocs,
                now,
                event.traceId()
        );
        outboxInbox.insertOutboxEvent(
                KafkaTopics.INDEX_GENERATION_PUBLISHED,
                String.valueOf(event.shardId()),
                "IndexGenerationPublishedEvent",
                EventEnvelope.create("IndexGenerationPublishedEvent", 1, String.valueOf(event.shardId()),
                        event.traceId(), published),
                now
        );
        return Optional.of(published);
    }

    public Optional<ShardManifestDocument> latestManifest(int shardId) throws Exception {
        Long currentGen = jdbc.queryForObject(
                "SELECT current_generation FROM indexmgr.shard_current_generation WHERE shard_id = ?",
                Long.class, shardId);
        if (currentGen == null || currentGen == 0L) {
            return Optional.empty();
        }
        return loadManifest(shardId, currentGen);
    }

    public Optional<ShardManifestDocument> loadManifest(int shardId, long generation) throws Exception {
        List<ShardManifestDocument> rows = jdbc.query("""
                SELECT segments_json::text AS segs, total_live_docs, published_at
                FROM indexmgr.shard_manifests
                WHERE shard_id = ? AND generation = ?
                """, (rs, rowNum) -> {
            try {
                List<ManifestSegmentItem> segs = objectMapper.readValue(rs.getString("segs"), SEGMENTS_LIST_TYPE);
                return new ShardManifestDocument(
                        shardId,
                        generation,
                        rs.getInt("total_live_docs"),
                        segs,
                        rs.getObject("published_at", OffsetDateTime.class).toInstant()
                );
            } catch (Exception ex) {
                throw new IllegalStateException("Corrupt manifest JSON in DB", ex);
            }
        }, shardId, generation);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<ShardManifestDocument> listRecentGenerations(int limit) {
        return jdbc.query("""
                SELECT shard_id, generation, segments_json::text AS segs, total_live_docs, published_at
                FROM indexmgr.shard_manifests
                ORDER BY published_at DESC, shard_id ASC, generation DESC
                LIMIT ?
                """, (rs, rowNum) -> {
            try {
                List<ManifestSegmentItem> segs = objectMapper.readValue(rs.getString("segs"), SEGMENTS_LIST_TYPE);
                return new ShardManifestDocument(
                        rs.getInt("shard_id"),
                        rs.getLong("generation"),
                        rs.getInt("total_live_docs"),
                        segs,
                        rs.getObject("published_at", OffsetDateTime.class).toInstant()
                );
            } catch (Exception ex) {
                throw new IllegalStateException("Corrupt manifest JSON in DB", ex);
            }
        }, Math.max(1, Math.min(100, limit)));
    }

    public List<ShardManifestDocument> listLatestShardManifests() {
        return jdbc.query("""
                SELECT m.shard_id, m.generation, m.segments_json::text AS segs, m.total_live_docs, m.published_at
                FROM indexmgr.shard_current_generation g
                JOIN indexmgr.shard_manifests m
                  ON m.shard_id = g.shard_id AND m.generation = g.current_generation
                ORDER BY m.shard_id ASC
                """, (rs, rowNum) -> {
            try {
                List<ManifestSegmentItem> segs = objectMapper.readValue(rs.getString("segs"), SEGMENTS_LIST_TYPE);
                return new ShardManifestDocument(
                        rs.getInt("shard_id"),
                        rs.getLong("generation"),
                        rs.getInt("total_live_docs"),
                        segs,
                        rs.getObject("published_at", OffsetDateTime.class).toInstant()
                );
            } catch (Exception ex) {
                throw new IllegalStateException("Corrupt manifest JSON in DB", ex);
            }
        });
    }

    @Transactional
    public void requestShardReplay(int shardId, long targetGeneration, String reason) {
        Instant now = clock.instant();
        String traceId = UUID.randomUUID().toString();
        IndexReplayRequestEvent replay = new IndexReplayRequestEvent(
                UUID.randomUUID().toString(), shardId, targetGeneration, reason, now, traceId);
        outboxInbox.insertOutboxEvent(
                KafkaTopics.INDEX_REPLAY_REQUESTED,
                String.valueOf(shardId),
                "IndexReplayRequestEvent",
                EventEnvelope.create("IndexReplayRequestEvent", 1, String.valueOf(shardId), traceId, replay),
                now
        );
    }

    private List<ManifestSegmentItem> loadSegmentsForGeneration(int shardId, long generation) throws Exception {
        if (generation <= 0L) {
            return List.of();
        }
        return loadManifest(shardId, generation)
                .map(ShardManifestDocument::segments)
                .orElse(List.of());
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public record ManifestSegmentItem(String segmentId, int docCount, String minioPrefix) {
    }

    public record ShardManifestDocument(
            int shardId,
            long generation,
            int totalLiveDocs,
            List<ManifestSegmentItem> segments,
            Instant publishedAt
    ) {
    }
}
