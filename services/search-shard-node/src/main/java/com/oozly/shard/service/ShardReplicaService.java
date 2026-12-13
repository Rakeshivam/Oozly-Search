package com.oozly.shard.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.IndexGenerationPublishedEvent;
import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.SearchableSegment;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.model.StoredDocumentInfo;
import com.oozly.core.ranking.GlobalCorpusStats;
import com.oozly.core.ranking.RankedSearchEngine;
import com.oozly.core.ranking.RankingProfile;
import com.oozly.core.ranking.ShardCorpusStats;
import com.oozly.core.search.SearchHit;
import com.oozly.core.search.SearchResult;
import com.oozly.core.storage.segment.DocumentStore;
import com.oozly.core.storage.segment.SegmentReader;
import com.oozly.core.storage.segment.SegmentWriter;
import com.oozly.infra.minio.MinioObjectHelper;
import com.oozly.shard.ShardNodeProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Hydrates immutable index segments from MinIO, performs atomic snapshot swaps,
 * sends replica heartbeats to index-manager, and executes 2-phase shard stats & candidate queries.
 */
@Service
public class ShardReplicaService {

    private static final Logger log = LoggerFactory.getLogger(ShardReplicaService.class);
    private static final List<String> SEGMENT_FILES = List.of(
            SegmentWriter.META_FILE,
            SegmentWriter.TERMS_FILE,
            SegmentWriter.POSTINGS_FILE,
            SegmentWriter.NORMS_FILE,
            DocumentStore.FILE_NAME
    );

    private final ShardNodeProperties properties;
    private final MinioObjectHelper minio;
    private final ObjectMapper objectMapper;
    private final TextAnalyzer analyzer;
    private final RestClient indexManagerClient;
    private final QueryCancellationRegistry cancellationRegistry;
    private final Clock clock;

    private final ConcurrentHashMap<Integer, AtomicReference<LoadedShardSnapshot>> snapshots = new ConcurrentHashMap<>();
    private final ExecutorService startupSyncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "shard-startup-sync");
        t.setDaemon(true);
        return t;
    });

    public ShardReplicaService(
            ShardNodeProperties properties,
            MinioObjectHelper minio,
            ObjectMapper objectMapper,
            TextAnalyzer analyzer,
            RestClient indexManagerClient,
            QueryCancellationRegistry cancellationRegistry,
            Clock clock
    ) {
        this.properties = properties;
        this.minio = minio;
        this.objectMapper = objectMapper;
        this.analyzer = analyzer;
        this.indexManagerClient = indexManagerClient;
        this.cancellationRegistry = cancellationRegistry;
        this.clock = clock;
        for (Integer shardId : properties.assignedShards()) {
            snapshots.put(shardId, new AtomicReference<>(new LoadedShardSnapshot(0L, List.of())));
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        startupSyncExecutor.submit(this::startupSyncAndRegister);
    }

    public void startupSyncAndRegister() {
        for (Integer shardId : properties.assignedShards()) {
            try {
                syncFromIndexManager(shardId);
            } catch (Exception ex) {
                log.debug("Initial sync skipped for shard {} (index-manager may be empty or starting): {}",
                        shardId, ex.getMessage());
            }
        }
        sendHeartbeats();
    }

    @Scheduled(fixedDelayString = "${oozly.shard.heartbeat-interval:5s}")
    public void sendHeartbeats() {
        for (Integer shardId : properties.assignedShards()) {
            long loadedGen = snapshots.get(shardId).get().generation();
            try {
                indexManagerClient.post()
                        .uri("/internal/cluster/replicas/register")
                        .body(new DistributedSearchContracts.ReplicaRegistrationRequest(
                                properties.replicaId() + "-s" + shardId,
                                shardId,
                                properties.selfBaseUrl(),
                                loadedGen
                        ))
                        .retrieve()
                        .toBodilessEntity();
            } catch (Exception ex) {
                log.debug("Replica heartbeat skipped for shard {}: {}", shardId, ex.getMessage());
            }
        }
    }

    public void onGenerationPublished(IndexGenerationPublishedEvent event) throws Exception {
        if (!properties.assignedShards().contains(event.shardId())) {
            return;
        }
        LoadedShardSnapshot current = snapshots.get(event.shardId()).get();
        if (event.generation() <= current.generation()) {
            return;
        }
        String manifestJson = minio.getUtf8String(event.manifestMinioKey());
        applyManifestJson(event.shardId(), manifestJson);
    }

    public long syncFromIndexManager(int shardId) throws Exception {
        if (!properties.assignedShards().contains(shardId)) {
            throw new IllegalArgumentException("Shard " + shardId + " not assigned to replica " + properties.replicaId());
        }
        String manifestJson = indexManagerClient.get()
                .uri("/internal/shards/{shardId}/manifest", shardId)
                .retrieve()
                .body(String.class);
        if (manifestJson == null || manifestJson.isBlank()) {
            return snapshots.get(shardId).get().generation();
        }
        return applyManifestJson(shardId, manifestJson);
    }

    private synchronized long applyManifestJson(int shardId, String manifestJson) throws Exception {
        JsonNode root = objectMapper.readTree(manifestJson);
        long generation = root.get("generation").asLong();
        LoadedShardSnapshot current = snapshots.get(shardId).get();
        if (generation <= current.generation()) {
            return current.generation();
        }

        List<SegmentAdapter> nextSegments = new ArrayList<>();
        try {
            JsonNode segmentsNode = root.get("segments");
            if (segmentsNode != null && segmentsNode.isArray()) {
                for (JsonNode segNode : segmentsNode) {
                    String segmentId = segNode.get("segmentId").asText();
                    String minioPrefix = segNode.get("minioPrefix").asText();
                    Path localSegDir = ensureSegmentHydrated(shardId, segmentId, minioPrefix);
                    SegmentReader reader = SegmentReader.open(localSegDir);
                    nextSegments.add(new SegmentAdapter(reader));
                }
            }
        } catch (Exception ex) {
            for (SegmentAdapter opened : nextSegments) {
                try {
                    opened.reader().close();
                } catch (IOException ignored) {
                }
            }
            throw ex;
        }

        LoadedShardSnapshot previous = snapshots.get(shardId).getAndSet(new LoadedShardSnapshot(generation, nextSegments));
        closeSnapshotQuietly(previous);
        sendHeartbeats();
        return generation;
    }

    private Path ensureSegmentHydrated(int shardId, String segmentId, String minioPrefix) throws IOException {
        Path segDir = Path.of(properties.cacheDir(), "shard-" + shardId, "segments", segmentId);
        if (Files.exists(segDir.resolve(SegmentWriter.META_FILE))) {
            try (SegmentReader ignored = SegmentReader.open(segDir)) {
                return segDir;
            } catch (RuntimeException | IOException corrupt) {
                log.warn("Cached segment {} on shard {} failed verification ({}); re-hydrating from MinIO",
                        segmentId, shardId, corrupt.getMessage());
                deleteDirectoryRecursively(segDir);
            }
        }
        Path staging = Path.of(properties.cacheDir(), "shard-" + shardId, "staging", segmentId);
        deleteDirectoryRecursively(staging);
        Files.createDirectories(staging);
        for (String file : SEGMENT_FILES) {
            minio.downloadFile(minioPrefix + "/" + file, staging.resolve(file));
        }
        try (SegmentReader ignored = SegmentReader.open(staging)) {
            // Verified hydrated segment before promoting to active cache
        }
        Files.createDirectories(segDir.getParent());
        deleteDirectoryRecursively(segDir);
        Files.move(staging, segDir, StandardCopyOption.REPLACE_EXISTING);
        return segDir;
    }

    private static void deleteDirectoryRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }

    public DistributedSearchContracts.ShardStatsResponse collectStats(
            int shardId,
            DistributedSearchContracts.ShardStatsRequest req
    ) {
        cancellationRegistry.throwIfCancelled(req.queryId());
        LoadedShardSnapshot snap = requireShardSnapshot(shardId);

        ShardCorpusStats stats = GlobalCorpusStats.collectShardStats(
                snap.segments(), new LinkedHashSet<>(req.analyzedTerms()));

        Map<String, Long> tokenSums = new HashMap<>();
        Map<String, Map<String, Integer>> fieldDfs = new HashMap<>();
        for (IndexField field : IndexField.values()) {
            tokenSums.put(field.fieldName(), stats.fieldTokenSums().getOrDefault(field, 0L));
            fieldDfs.put(field.fieldName(), stats.fieldTermDocFreqs().getOrDefault(field, Map.of()));
        }
        return new DistributedSearchContracts.ShardStatsResponse(
                shardId,
                properties.replicaId(),
                snap.generation(),
                stats.liveDocCount(),
                tokenSums,
                fieldDfs,
                stats.anyFieldTermDocFreqs()
        );
    }

    public DistributedSearchContracts.ShardCandidateResponse generateCandidates(
            int shardId,
            DistributedSearchContracts.ShardCandidateRequest req
    ) {
        cancellationRegistry.throwIfCancelled(req.queryId());
        LoadedShardSnapshot snap = requireShardSnapshot(shardId);

        List<CancellableSegmentView> views = snap.segments().stream()
                .map(seg -> new CancellableSegmentView(seg, req.queryId(), cancellationRegistry))
                .toList();

        GlobalCorpusStats globalStats = toGlobalCorpusStats(req.globalStats());
        RankingProfile profile = resolveProfile(req.profileName());
        RankedSearchEngine engine = new RankedSearchEngine(views, analyzer, null, clock);

        SearchResult result = engine.search(req.rawQuery(), req.topK(), profile, req.includeExplanations(), globalStats);
        cancellationRegistry.throwIfCancelled(req.queryId());

        List<DistributedSearchContracts.CandidateHitDto> hits = result.hits().stream()
                .map(hit -> toDto(shardId, properties.replicaId(), hit))
                .toList();

        return new DistributedSearchContracts.ShardCandidateResponse(
                shardId,
                properties.replicaId(),
                snap.generation(),
                result.totalHits(),
                hits
        );
    }

    public Map<String, Object> shardHealth(int shardId) {
        LoadedShardSnapshot snap = requireShardSnapshot(shardId);
        int docs = snap.segments().stream().mapToInt(SearchableSegment::liveDocCount).sum();
        return Map.of(
                "replicaId", properties.replicaId(),
                "shardId", shardId,
                "loadedGeneration", snap.generation(),
                "segmentCount", snap.segments().size(),
                "docCount", docs
        );
    }

    private LoadedShardSnapshot requireShardSnapshot(int shardId) {
        AtomicReference<LoadedShardSnapshot> ref = snapshots.get(shardId);
        if (ref == null) {
            throw new IllegalArgumentException("Shard " + shardId + " not hosted on replica " + properties.replicaId());
        }
        return ref.get();
    }

    private static GlobalCorpusStats toGlobalCorpusStats(DistributedSearchContracts.GlobalCorpusStatsDto dto) {
        if (dto == null) {
            return null;
        }
        Map<IndexField, Double> avgLengths = new EnumMap<>(IndexField.class);
        Map<IndexField, Map<String, Integer>> fieldDfs = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            avgLengths.put(field, dto.avgFieldLengths().getOrDefault(field.fieldName(), 0.0));
            fieldDfs.put(field, dto.fieldTermDocFreqs().getOrDefault(field.fieldName(), Map.of()));
        }
        return new GlobalCorpusStats(dto.totalDocuments(), avgLengths, fieldDfs, dto.anyFieldTermDocFreqs());
    }

    private static RankingProfile resolveProfile(String name) {
        if (name == null) {
            return RankingProfile.fullComposite();
        }
        return switch (name.toUpperCase(java.util.Locale.ROOT)) {
            case "TF_IDF" -> RankingProfile.tfIdfDefault();
            case "BM25" -> RankingProfile.bm25Default();
            case "BM25F" -> RankingProfile.bm25fDefault();
            case "BM25F_PHRASE_PROXIMITY" -> RankingProfile.bm25fWithPhraseAndProximity();
            default -> RankingProfile.fullComposite();
        };
    }

    private static DistributedSearchContracts.CandidateHitDto toDto(int shardId, String replicaId, SearchHit hit) {
        return new DistributedSearchContracts.CandidateHitDto(
                shardId, replicaId, hit.docId(), hit.score(), hit.title(), hit.snippet(), hit.explanation());
    }

    private static void closeSnapshotQuietly(LoadedShardSnapshot snapshot) {
        for (SegmentAdapter seg : snapshot.segments()) {
            try {
                seg.reader().close();
            } catch (IOException ignored) {
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        startupSyncExecutor.shutdownNow();
        for (AtomicReference<LoadedShardSnapshot> ref : snapshots.values()) {
            closeSnapshotQuietly(ref.get());
        }
    }

    private record LoadedShardSnapshot(long generation, List<SegmentAdapter> segments) {
    }

    private static final class SegmentAdapter implements SearchableSegment {
        private final SegmentReader reader;

        private SegmentAdapter(SegmentReader reader) {
            this.reader = reader;
        }

        SegmentReader reader() {
            return reader;
        }

        @Override
        public int liveDocCount() {
            return reader.docCount();
        }

        @Override
        public int maxDocIdExclusive() {
            return reader.docCount();
        }

        @Override
        public boolean isLive(int localDocId) {
            return localDocId >= 0 && localDocId < reader.docCount();
        }

        @Override
        public long fieldTokenSum(IndexField field) {
            return reader.metadata().fieldTokenSums().getOrDefault(field, 0L);
        }

        @Override
        public int docLength(IndexField field, int localDocId) {
            return reader.docLength(field, localDocId);
        }

        @Override
        public int docFreq(IndexField field, String analyzedTerm) {
            return reader.docFreq(field, analyzedTerm);
        }

        @Override
        public Optional<PostingsCursor> liveCursor(IndexField field, String analyzedTerm) throws IOException {
            return reader.postingsCursor(field, analyzedTerm, null);
        }

        @Override
        public StoredDocumentInfo storedDocument(int localDocId) throws IOException {
            SearchDocument doc = reader.readStoredDocument(localDocId);
            String body = doc.body();
            String snippet = body.length() <= 240 ? body : body.substring(0, 240) + "...";
            return new StoredDocumentInfo(localDocId, doc.docId(), doc.title(), snippet,
                    doc.publishedAt(), doc.inboundLinkCount());
        }
    }

    private static final class CancellableSegmentView implements SearchableSegment {
        private final SearchableSegment delegate;
        private final String queryId;
        private final QueryCancellationRegistry registry;

        private CancellableSegmentView(
                SearchableSegment delegate,
                String queryId,
                QueryCancellationRegistry registry
        ) {
            this.delegate = delegate;
            this.queryId = queryId;
            this.registry = registry;
        }

        @Override
        public int liveDocCount() {
            return delegate.liveDocCount();
        }

        @Override
        public int maxDocIdExclusive() {
            return delegate.maxDocIdExclusive();
        }

        @Override
        public boolean isLive(int localDocId) {
            return delegate.isLive(localDocId);
        }

        @Override
        public long fieldTokenSum(IndexField field) {
            return delegate.fieldTokenSum(field);
        }

        @Override
        public int docLength(IndexField field, int localDocId) {
            return delegate.docLength(field, localDocId);
        }

        @Override
        public int docFreq(IndexField field, String analyzedTerm) {
            return delegate.docFreq(field, analyzedTerm);
        }

        @Override
        public Optional<PostingsCursor> liveCursor(IndexField field, String analyzedTerm) throws IOException {
            registry.throwIfCancelled(queryId);
            Optional<PostingsCursor> opt = delegate.liveCursor(field, analyzedTerm);
            if (opt.isEmpty()) {
                return Optional.empty();
            }
            PostingsCursor raw = opt.get();
            return Optional.of(new PostingsCursor() {
                @Override
                public int docId() {
                    return raw.docId();
                }

                @Override
                public int termFreq() {
                    return raw.termFreq();
                }

                @Override
                public int positionAt(int index) {
                    return raw.positionAt(index);
                }

                @Override
                public int nextDoc() {
                    registry.throwIfCancelled(queryId);
                    return raw.nextDoc();
                }

                @Override
                public int advance(int targetDocId) {
                    registry.throwIfCancelled(queryId);
                    return raw.advance(targetDocId);
                }

                @Override
                public int docFreq() {
                    return raw.docFreq();
                }
            });
        }

        @Override
        public StoredDocumentInfo storedDocument(int localDocId) throws IOException {
            return delegate.storedDocument(localDocId);
        }
    }
}
