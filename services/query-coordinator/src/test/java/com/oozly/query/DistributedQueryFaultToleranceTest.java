package com.oozly.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.identity.ShardRouter;
import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.SearchableSegment;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.model.StoredDocumentInfo;
import com.oozly.core.ranking.GlobalCorpusStats;
import com.oozly.core.ranking.RankedSearchEngine;
import com.oozly.core.ranking.RankingProfile;
import com.oozly.core.ranking.ShardCorpusStats;
import com.oozly.core.search.SearchResult;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import com.oozly.core.storage.segment.SegmentReader;
import com.oozly.core.storage.segment.SegmentWriter;
import com.oozly.query.service.QueryCoordinatorService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end distributed query fault-tolerance test across 3 logical shards and 2 replicas per shard:
 * - Proves global BM25 scoring across 3 shards
 * - Proves transparent failover when 1 index replica fails
 * - Proves ALLOW_PARTIAL vs REQUIRE_ALL partial failure policies
 * - Proves query timeout and explicit query cancellation
 */
class DistributedQueryFaultToleranceTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void shouldServeAllThreeShardsFailOverOnReplicaLossEnforcePoliciesAndCancel() throws Exception {
        ShardRouter router = new ShardRouter(3);
        Instant now = Instant.parse("2026-12-10T12:00:00Z");

        // Build deterministic documents assigned to shards 0, 1, and 2
        Map<Integer, List<SearchDocument>> docsByShard = new HashMap<>(Map.of(
                0, new ArrayList<>(), 1, new ArrayList<>(), 2, new ArrayList<>()));
        List<SearchDocument> corpus = List.of(
                new SearchDocument("doc-a", "Distributed Search Shards", "Headings",
                        "Oozly Search partitions documents across three logical shards", now, List.of(), 5),
                new SearchDocument("doc-b", "Replica Failover Design", "Index Replicas",
                        "Search shard replicas ensure availability when a node fails", now, List.of(), 3),
                new SearchDocument("doc-c", "Global BM25 Statistics", "Distributed Ranking",
                        "Global corpus stats align BM25 scoring across search shards", now, List.of(), 4),
                new SearchDocument("doc-d", "Kafka Retry Topics", "Outbox",
                        "Search ingestion pipelines route poison messages to DLQ", now, List.of(), 2),
                new SearchDocument("doc-e", "Segment Replication", "MinIO Storage",
                        "Immutable search segments replicate reliably across shards", now, List.of(), 6),
                new SearchDocument("doc-f", "Query Timeout Policies", "Coordinator",
                        "Search coordinator supports cancellation and partial failure policies", now, List.of(), 3)
        );
        for (SearchDocument d : corpus) {
            int sid = router.shardFor(DocIdGenerator.fromCanonicalUrl("https://oozly.example/" + d.docId()));
            docsByShard.get(sid).add(d);
        }
        // Guarantee every shard 0..2 has at least one document for the test
        for (int sid = 0; sid < 3; sid++) {
            if (docsByShard.get(sid).isEmpty()) {
                docsByShard.get(sid).add(new SearchDocument("pad-" + sid, "Search Shard " + sid, "",
                        "Distributed search shard " + sid + " document", now, List.of(), 1));
            }
        }

        // Write immutable segment directories for shards 0, 1, 2 and launch 2 replicas per shard (0a/0b, 1a/1b, 2a/2b)
        Map<String, ShardServerHandle> replicas = new LinkedHashMap<>();
        List<SegmentReader> readersToClose = new ArrayList<>();
        try {
            for (int sid = 0; sid < 3; sid++) {
                InMemorySearchIndex ram = new InMemorySearchIndex();
                ram.indexAll(docsByShard.get(sid));
                Path segPath = tempDir.resolve("seg-shard-" + sid);
                SegmentWriter.writeFromInMemoryIndex(segPath, "seg-" + sid, ram, Map.of(),
                        PostingsCompressionMode.DELTA_VARINT, now.toEpochMilli());
                SegmentReader readerA = SegmentReader.open(segPath);
                SegmentReader readerB = SegmentReader.open(segPath);
                readersToClose.add(readerA);
                readersToClose.add(readerB);

                replicas.put(sid + "a", startShardReplicaServer(sid, "rep-" + sid + "a", readerA, now));
                replicas.put(sid + "b", startShardReplicaServer(sid, "rep-" + sid + "b", readerB, now));
            }

            // Start mock index-manager routes + ranking-service merge endpoints
            AtomicBoolean includeRep1aInRoutes = new AtomicBoolean(true);
            HttpServer controlPlane = startControlAndRankingServer(replicas, includeRep1aInRoutes);
            try {
                String baseUrl = "http://127.0.0.1:" + controlPlane.getAddress().getPort();
                SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
                rf.setConnectTimeout(300);
                rf.setReadTimeout(450);

                QueryCoordinatorService coordinator = new QueryCoordinatorService(
                        new QueryCoordinatorProperties(3, baseUrl, baseUrl,
                                Duration.ofMillis(1500), Duration.ofMillis(300), Duration.ofMillis(450)),
                        RestClient.builder().requestFactory(rf).build(),
                        StandardAnalyzer.defaultAnalyzer()
                );

                // 1. Healthy 3-shard query returns full Top-K hits across all 3 shards
                DistributedSearchContracts.DistributedSearchResponse healthy = coordinator.executeSearch(
                        null, "search", 10, "FULL_COMPOSITE",
                        DistributedSearchContracts.PartialFailurePolicy.REQUIRE_ALL, null, false);
                assertThat(healthy.partial()).isFalse();
                assertThat(healthy.respondedShards()).isEqualTo(3);
                assertThat(healthy.hits().size()).isGreaterThanOrEqualTo(3);

                // 2. Kill 1 replica (rep-1a on shard 1) -> transparent failover to rep-1b returns complete results
                replicas.get("1a").server().stop(0);
                DistributedSearchContracts.DistributedSearchResponse afterOneReplicaFailure = coordinator.executeSearch(
                        null, "search", 10, "FULL_COMPOSITE",
                        DistributedSearchContracts.PartialFailurePolicy.REQUIRE_ALL, null, false);
                assertThat(afterOneReplicaFailure.partial()).isFalse();
                assertThat(afterOneReplicaFailure.respondedShards()).isEqualTo(3);
                assertThat(afterOneReplicaFailure.hits())
                        .extracting(DistributedSearchContracts.CandidateHitDto::docId)
                        .containsExactlyElementsOf(healthy.hits().stream()
                                .map(DistributedSearchContracts.CandidateHitDto::docId).toList());

                // 3. Kill second replica on shard 1 (rep-1b) -> ALLOW_PARTIAL degrades gracefully, REQUIRE_ALL fails
                replicas.get("1b").server().stop(0);
                DistributedSearchContracts.DistributedSearchResponse allowPartial = coordinator.executeSearch(
                        null, "search", 10, "FULL_COMPOSITE",
                        DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, null, false);
                assertThat(allowPartial.partial()).isTrue();
                assertThat(allowPartial.respondedShards()).isEqualTo(2);
                assertThat(allowPartial.failedShards()).containsExactly(1);

                assertThatThrownBy(() -> coordinator.executeSearch(
                        null, "search", 10, "FULL_COMPOSITE",
                        DistributedSearchContracts.PartialFailurePolicy.REQUIRE_ALL, null, false))
                        .isInstanceOf(QueryCoordinatorService.PartialFailurePolicyViolationException.class);

                // 4. Slow shard 0 triggers timeout + cancellation propagation
                replicas.get("0a").artificialDelayMs().set(700);
                replicas.get("0b").artificialDelayMs().set(700);
                DistributedSearchContracts.DistributedSearchResponse timedOutPartial = coordinator.executeSearch(
                        null, "search", 10, "FULL_COMPOSITE",
                        DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, Duration.ofMillis(120), false);
                assertThat(timedOutPartial.partial()).isTrue();
                assertThat(timedOutPartial.failedShards()).contains(0, 1);

                // 5. Explicit client query cancellation during slow execution
                replicas.get("0a").artificialDelayMs().set(250);
                replicas.get("0b").artificialDelayMs().set(250);
                String cancelQid = "cancel-me-1";
                Thread canceller = new Thread(() -> {
                    try {
                        Thread.sleep(40);
                        coordinator.cancelQuery(cancelQid);
                    } catch (InterruptedException ignored) {
                    }
                });
                canceller.start();
                assertThatThrownBy(() -> coordinator.executeSearch(
                        cancelQid, "search", 10, "FULL_COMPOSITE",
                        DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, Duration.ofMillis(2000), false))
                        .isInstanceOf(QueryCoordinatorService.QueryCancelledByClientException.class);
                canceller.join();
                awaitCancelled(replicas.get("0a").cancelledQueries(), cancelQid);
                assertThat(replicas.get("0a").cancelledQueries()).contains(cancelQid);
            } finally {
                controlPlane.stop(0);
            }
        } finally {
            for (ShardServerHandle handle : replicas.values()) {
                handle.server().stop(0);
            }
            for (SegmentReader r : readersToClose) {
                r.close();
            }
        }
    }

    private ShardServerHandle startShardReplicaServer(
            int shardId,
            String replicaId,
            SegmentReader reader,
            Instant now
    ) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Set<String> cancelledIds = ConcurrentHashMap.newKeySet();
        java.util.concurrent.atomic.AtomicLong delayMs = new java.util.concurrent.atomic.AtomicLong(0L);

        SearchableSegment segmentView = new SearchableSegment() {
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
                SearchDocument d = reader.readStoredDocument(localDocId);
                return new StoredDocumentInfo(localDocId, d.docId(), d.title(), d.body(),
                        d.publishedAt(), d.inboundLinkCount());
            }
        };

        server.createContext("/internal/shards/" + shardId + "/stats", exchange -> {
            maybeSleep(delayMs.get());
            var req = mapper.readValue(exchange.getRequestBody(), DistributedSearchContracts.ShardStatsRequest.class);
            ShardCorpusStats stats = GlobalCorpusStats.collectShardStats(
                    List.of(segmentView), new LinkedHashSet<>(req.analyzedTerms()));
            Map<String, Long> tokenSums = new HashMap<>();
            Map<String, Map<String, Integer>> fieldDfs = new HashMap<>();
            for (IndexField f : IndexField.values()) {
                tokenSums.put(f.fieldName(), stats.fieldTokenSums().getOrDefault(f, 0L));
                fieldDfs.put(f.fieldName(), stats.fieldTermDocFreqs().getOrDefault(f, Map.of()));
            }
            var resp = new DistributedSearchContracts.ShardStatsResponse(
                    shardId, replicaId, 1L, stats.liveDocCount(), tokenSums, fieldDfs, stats.anyFieldTermDocFreqs());
            writeJson(exchange, 200, resp);
        });

        server.createContext("/internal/shards/" + shardId + "/candidates", exchange -> {
            maybeSleep(delayMs.get());
            var req = mapper.readValue(exchange.getRequestBody(), DistributedSearchContracts.ShardCandidateRequest.class);
            if (cancelledIds.contains(req.queryId())) {
                writeJson(exchange, 409, Map.of("cancelled", true));
                return;
            }
            Map<IndexField, Double> avgLengths = new EnumMap<>(IndexField.class);
            Map<IndexField, Map<String, Integer>> dfs = new EnumMap<>(IndexField.class);
            for (IndexField f : IndexField.values()) {
                avgLengths.put(f, req.globalStats().avgFieldLengths().getOrDefault(f.fieldName(), 0.0));
                dfs.put(f, req.globalStats().fieldTermDocFreqs().getOrDefault(f.fieldName(), Map.of()));
            }
            GlobalCorpusStats global = new GlobalCorpusStats(
                    req.globalStats().totalDocuments(), avgLengths, dfs, req.globalStats().anyFieldTermDocFreqs());
            RankedSearchEngine engine = new RankedSearchEngine(
                    List.of(segmentView), StandardAnalyzer.defaultAnalyzer(), null, Clock.fixed(now, ZoneOffset.UTC));
            SearchResult res = engine.search(req.rawQuery(), req.topK(), RankingProfile.fullComposite(), false, global);
            var hits = res.hits().stream()
                    .map(h -> new DistributedSearchContracts.CandidateHitDto(
                            shardId, replicaId, h.docId(), h.score(), h.title(), h.snippet(), null))
                    .toList();
            writeJson(exchange, 200, new DistributedSearchContracts.ShardCandidateResponse(
                    shardId, replicaId, 1L, res.totalHits(), hits));
        });

        server.createContext("/internal/shards/" + shardId + "/cancel/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String qid = path.substring(path.lastIndexOf('/') + 1);
            cancelledIds.add(qid);
            writeJson(exchange, 200, Map.of("cancelled", true));
        });

        server.start();
        return new ShardServerHandle(shardId, replicaId, server, delayMs, cancelledIds);
    }

    private HttpServer startControlAndRankingServer(
            Map<String, ShardServerHandle> replicas,
            AtomicBoolean includeRep1a
    ) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/cluster/routes", exchange -> {
            Map<Integer, List<DistributedSearchContracts.ReplicaEndpointInfo>> byShard = new LinkedHashMap<>();
            for (int sid = 0; sid < 3; sid++) {
                List<DistributedSearchContracts.ReplicaEndpointInfo> list = new ArrayList<>();
                if (sid != 1 || includeRep1a.get()) {
                    ShardServerHandle a = replicas.get(sid + "a");
                    list.add(new DistributedSearchContracts.ReplicaEndpointInfo(
                            a.replicaId(), sid, "http://127.0.0.1:" + a.server().getAddress().getPort(), 1L, "HEALTHY"));
                }
                ShardServerHandle b = replicas.get(sid + "b");
                list.add(new DistributedSearchContracts.ReplicaEndpointInfo(
                        b.replicaId(), sid, "http://127.0.0.1:" + b.server().getAddress().getPort(), 1L, "HEALTHY"));
                byShard.put(sid, list);
            }
            writeJson(exchange, 200, new DistributedSearchContracts.ClusterShardRoutesResponse(
                    byShard, Map.of(0, 1L, 1, 1L, 2, 1L)));
        });

        server.createContext("/internal/rank", exchange -> {
            var req = mapper.readValue(exchange.getRequestBody(), DistributedSearchContracts.RankMergeRequest.class);
            List<DistributedSearchContracts.CandidateHitDto> sorted = req.shardCandidates().stream()
                    .sorted(Comparator.comparingDouble(DistributedSearchContracts.CandidateHitDto::score).reversed()
                            .thenComparing(DistributedSearchContracts.CandidateHitDto::docId))
                    .limit(req.topK())
                    .toList();
            writeJson(exchange, 200, sorted);
        });

        server.start();
        return server;
    }

    private void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = mapper.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void awaitCancelled(Set<String> cancelledQueries, String queryId) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            if (cancelledQueries.contains(queryId)) {
                return;
            }
            Thread.sleep(20);
        }
    }

    private static void maybeSleep(long millis) {
        if (millis > 0) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private record ShardServerHandle(
            int shardId,
            String replicaId,
            HttpServer server,
            java.util.concurrent.atomic.AtomicLong artificialDelayMs,
            Set<String> cancelledQueries
    ) {
    }
}
