package com.oozly.indexer.service;

import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.IndexReplayRequestEvent;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.events.SegmentBuiltEvent;
import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import com.oozly.core.storage.engine.PersistentSearchEngine;
import com.oozly.core.storage.manifest.IndexManifest;
import com.oozly.core.storage.manifest.ManifestStore;
import com.oozly.core.storage.segment.DocumentStore;
import com.oozly.core.storage.segment.SegmentWriter;
import com.oozly.indexer.IndexerProperties;
import com.oozly.infra.jdbc.OutboxInboxJdbcHelper;
import com.oozly.infra.minio.MinioObjectHelper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Manages per-shard local PersistentSearchEngine instances, flushes immutable segments to MinIO,
 * emits SegmentBuiltEvent via Transactional Outbox, and supports replay/reconciliation.
 */
@Service
public class ShardIndexingService {

    private static final Logger log = LoggerFactory.getLogger(ShardIndexingService.class);
    public static final String CONSUMER_GROUP = "indexing-worker-cg";
    private static final List<String> SEGMENT_FILES = List.of(
            SegmentWriter.META_FILE,
            SegmentWriter.TERMS_FILE,
            SegmentWriter.POSTINGS_FILE,
            SegmentWriter.NORMS_FILE,
            DocumentStore.FILE_NAME
    );

    private final IndexerProperties properties;
    private final JdbcTemplate jdbc;
    private final OutboxInboxJdbcHelper outboxInbox;
    private final MinioObjectHelper minio;
    private final Clock clock;
    private final ConcurrentHashMap<Integer, ShardState> shardEngines = new ConcurrentHashMap<>();

    public ShardIndexingService(
            IndexerProperties properties,
            JdbcTemplate jdbc,
            OutboxInboxJdbcHelper outboxInbox,
            MinioObjectHelper minio,
            Clock clock
    ) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.outboxInbox = outboxInbox;
        this.minio = minio;
        this.clock = clock;
    }

    @Transactional
    public boolean processDocument(DocumentProcessedEvent event) throws IOException {
        Instant now = clock.instant();
        if (!outboxInbox.markInboxProcessed(CONSUMER_GROUP, event.eventId(), now)) {
            return false;
        }

        if (isContentAlreadyIndexed(event.shardId(), event.docId(), event.contentSha256())) {
            return false;
        }

        ShardState state = getOrOpenShard(event.shardId());
        String headingsText = event.headings().stream()
                .map(DocumentProcessedEvent.HeadingSection::text)
                .collect(Collectors.joining(" "));
        List<String> outlinks = event.outgoingLinks().stream()
                .map(DocumentProcessedEvent.OutgoingLink::targetUrl)
                .toList();

        SearchDocument doc = new SearchDocument(
                event.docId(),
                event.title(),
                headingsText,
                event.mainContent(),
                event.publishedAt(),
                outlinks,
                0
        );

        state.engine().indexDocument(doc);
        int buffered = state.pendingDocs().incrementAndGet();

        jdbc.update("""
                INSERT INTO indexer.shard_indexed_docs (shard_id, doc_id, content_sha256, indexed_at)
                VALUES (?, ?, ?, NOW())
                ON CONFLICT (shard_id, doc_id) DO UPDATE SET
                    content_sha256 = EXCLUDED.content_sha256,
                    indexed_at = NOW()
                """, event.shardId(), event.docId(), event.contentSha256());

        if (buffered >= properties.autoFlushDocs()) {
            flushShardInternal(event.shardId(), state, event.traceId(), now);
        }
        return true;
    }

    @Transactional
    public Optional<SegmentBuiltEvent> flushShard(int shardId) throws IOException {
        ShardState state = getOrOpenShard(shardId);
        return flushShardInternal(shardId, state, UUID.randomUUID().toString(), clock.instant());
    }

    @Scheduled(fixedDelayString = "${oozly.indexer.flush-interval:5s}")
    public void scheduledFlushAllShards() {
        for (Integer shardId : shardEngines.keySet()) {
            try {
                flushShard(shardId);
            } catch (Exception ex) {
                log.warn("Scheduled flush failed for shard {}: {}", shardId, ex.getMessage());
            }
        }
    }

    @Transactional
    public void handleReplayRequest(IndexReplayRequestEvent replay) throws IOException {
        Instant now = clock.instant();
        if (!outboxInbox.markInboxProcessed(CONSUMER_GROUP + "-replay", replay.eventId(), now)) {
            return;
        }
        ShardState state = getOrOpenShard(replay.shardId());
        Path shardDir = shardRoot(replay.shardId());
        Optional<IndexManifest> manifestOpt = new ManifestStore(shardDir.resolve("manifests")).loadCurrent();
        if (manifestOpt.isEmpty()) {
            flushShardInternal(replay.shardId(), state, replay.traceId(), now);
            return;
        }
        for (IndexManifest.SegmentEntry seg : manifestOpt.get().segments()) {
            String prefix = uploadSegmentToMinio(replay.shardId(), shardDir, seg.segmentId());
            SegmentBuiltEvent built = new SegmentBuiltEvent(
                    UUID.randomUUID().toString(),
                    replay.shardId(),
                    seg.segmentId(),
                    seg.docCount(),
                    prefix,
                    SEGMENT_FILES,
                    manifestOpt.get().lastCommittedWalSeqNo(),
                    now,
                    replay.traceId()
            );
            outboxInbox.insertOutboxEvent(
                    KafkaTopics.INDEX_SEGMENT_BUILT,
                    String.valueOf(replay.shardId()),
                    "SegmentBuiltEvent",
                    EventEnvelope.create("SegmentBuiltEvent", 1, String.valueOf(replay.shardId()), replay.traceId(), built),
                    now
            );
        }
    }

    private Optional<SegmentBuiltEvent> flushShardInternal(
            int shardId,
            ShardState state,
            String traceId,
            Instant now
    ) throws IOException {
        long prevGen = state.engine().currentGeneration();
        long newGen = state.engine().commit();
        if (newGen == prevGen) {
            state.pendingDocs().set(0);
            return Optional.empty();
        }
        state.pendingDocs().set(0);

        Path shardDir = shardRoot(shardId);
        Optional<IndexManifest> manifestOpt = new ManifestStore(shardDir.resolve("manifests")).loadCurrent();
        if (manifestOpt.isEmpty() || manifestOpt.get().segments().isEmpty()) {
            return Optional.empty();
        }
        IndexManifest manifest = manifestOpt.get();
        IndexManifest.SegmentEntry latestSeg = manifest.segments().get(manifest.segments().size() - 1);
        String prefix = uploadSegmentToMinio(shardId, shardDir, latestSeg.segmentId());

        SegmentBuiltEvent built = new SegmentBuiltEvent(
                UUID.randomUUID().toString(),
                shardId,
                latestSeg.segmentId(),
                latestSeg.docCount(),
                prefix,
                SEGMENT_FILES,
                manifest.lastCommittedWalSeqNo(),
                now,
                traceId
        );
        outboxInbox.insertOutboxEvent(
                KafkaTopics.INDEX_SEGMENT_BUILT,
                String.valueOf(shardId),
                "SegmentBuiltEvent",
                EventEnvelope.create("SegmentBuiltEvent", 1, String.valueOf(shardId), traceId, built),
                now
        );
        return Optional.of(built);
    }

    private String uploadSegmentToMinio(int shardId, Path shardDir, String segmentId) {
        String prefix = "shards/" + shardId + "/segments/" + segmentId;
        Path localSegDir = shardDir.resolve("segments").resolve(segmentId);
        for (String file : SEGMENT_FILES) {
            Path localFile = localSegDir.resolve(file);
            if (!Files.exists(localFile)) {
                throw new IllegalStateException("Missing segment file before upload: " + localFile);
            }
            minio.uploadFileIdempotently(prefix + "/" + file, localFile);
        }
        return prefix;
    }

    private boolean isContentAlreadyIndexed(int shardId, String docId, String contentSha256) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM indexer.shard_indexed_docs
                WHERE shard_id = ? AND doc_id = ? AND content_sha256 = ?
                """, Integer.class, shardId, docId, contentSha256);
        return count != null && count > 0;
    }

    private ShardState getOrOpenShard(int shardId) {
        return shardEngines.computeIfAbsent(shardId, id -> {
            try {
                Path dir = shardRoot(id);
                PersistentSearchEngine engine = PersistentSearchEngine.open(
                        dir, StandardAnalyzer.defaultAnalyzer(), PostingsCompressionMode.DELTA_VARINT, 0, true);
                return new ShardState(engine, new AtomicInteger(0));
            } catch (IOException ex) {
                throw new IllegalStateException("Failed opening PersistentSearchEngine for shard " + id, ex);
            }
        });
    }

    private Path shardRoot(int shardId) {
        return Path.of(properties.dataDir(), "shard-" + shardId);
    }

    @PreDestroy
    public void shutdown() {
        for (ShardState state : shardEngines.values()) {
            try {
                state.engine().close();
            } catch (IOException ignored) {
            }
        }
    }

    private record ShardState(PersistentSearchEngine engine, AtomicInteger pendingDocs) {
    }
}
