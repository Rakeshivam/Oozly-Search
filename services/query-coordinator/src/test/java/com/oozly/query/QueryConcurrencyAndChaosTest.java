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
import com.oozly.query.service.QueryAnalyticsService;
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
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Automated production-readiness stress and chaos suite for distributed querying:
 * - High query concurrency (200 parallel requests via virtual threads)
 * - Shard unavailability + partial-failure policy enforcement
 * - Analytics percentile & zero-result query verification
 */
class QueryConcurrencyAndChaosTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void shouldHandleHighQueryConcurrencyWithShardOutageAndAccurateAnalytics() throws Exception {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        ShardRouter router = new ShardRouter(3);
        Map<Integer, List<SearchDocument>> docsByShard = new HashMap<>();
        docsByShard.put(0, new ArrayList<>());
        docsByShard.put(1, new ArrayList<>());
        docsByShard.put(2, new ArrayList<>());

        for (int i = 0; i < 60; i++) {
            String id = DocIdGenerator.fromCanonicalUrl("https://oozly.dev/doc/" + i);
            int sid = router.shardFor(id);
            docsByShard.get(sid).add(new SearchDocument(
                    id,
                    "Distributed Shards " + i,
                    "Architecture",
                    "Oozly high concurrency query stress test document " + i,
                    now,
                    List.of(),
                    i % 5
            ));
        }

        List<ShardServer> servers = new ArrayList<>();
        for (int sid = 0; sid < 3; sid++) {
            servers.add(startMockShard(sid, "r-" + sid, docsByShard.get(sid), now));
        }

        AtomicBoolean indexManagerDown = new AtomicBoolean(false);
        HttpServer controlPlane = startControlPlane(servers, indexManagerDown);

        try {
            QueryCoordinatorProperties props = new QueryCoordinatorProperties(
                    3,
                    "http://127.0.0.1:" + controlPlane.getAddress().getPort(),
                    "http://127.0.0.1:" + controlPlane.getAddress().getPort(),
                    Duration.ofSeconds(3),
                    Duration.ofMillis(400),
                    Duration.ofMillis(1200)
            );
            SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
            rf.setConnectTimeout(400);
            rf.setReadTimeout(1200);

            QueryAnalyticsService analytics = new QueryAnalyticsService(Clock.fixed(now, ZoneOffset.UTC));
            QueryCoordinatorService coordinator = new QueryCoordinatorService(
                    props,
                    RestClient.builder().requestFactory(rf).build(),
                    StandardAnalyzer.defaultAnalyzer(),
                    analytics
            );

            // 1. High concurrency stress: 200 concurrent search queries (mix of hits and zero-result queries)
            int totalConcurrent = 200;
            AtomicInteger nonEmptySuccess = new AtomicInteger();
            try (var vExec = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Callable<DistributedSearchContracts.DistributedSearchResponse>> calls = new ArrayList<>(totalConcurrent);
                for (int i = 0; i < totalConcurrent; i++) {
                    final boolean zeroQuery = (i % 10 == 0);
                    calls.add(() -> coordinator.executeSearch(
                            null,
                            zeroQuery ? "nonexistenttermxyz999" : "distributed concurrency",
                            10,
                            "FULL_COMPOSITE",
                            DistributedSearchContracts.PartialFailurePolicy.REQUIRE_ALL,
                            null,
                            false
                    ));
                }
                List<Future<DistributedSearchContracts.DistributedSearchResponse>> futures = vExec.invokeAll(calls);
                for (Future<DistributedSearchContracts.DistributedSearchResponse> f : futures) {
                    var resp = f.get();
                    assertThat(resp.partial()).isFalse();
                    assertThat(resp.respondedShards()).isEqualTo(3);
                    if (!resp.hits().isEmpty()) {
                        nonEmptySuccess.incrementAndGet();
                    }
                }
            }

            assertThat(nonEmptySuccess.get()).isEqualTo(180);

            var stats = analytics.snapshot();
            assertThat(stats.totalQueries()).isEqualTo(200L);
            assertThat(stats.zeroResultQueries()).isEqualTo(20L);
            assertThat(stats.zeroResultRate()).isBetween(0.09, 0.11);
            assertThat(stats.latency().p99Ms()).isGreaterThanOrEqualTo(stats.latency().p50Ms());

            // 2. Kill shard 2 completely -> ALLOW_PARTIAL returns 2/3 shards, REQUIRE_ALL fails closed
            servers.get(2).server().stop(0);

            var partialResp = coordinator.executeSearch(
                    null, "distributed", 10, "FULL_COMPOSITE",
                    DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, null, false);
            assertThat(partialResp.partial()).isTrue();
            assertThat(partialResp.respondedShards()).isEqualTo(2);
            assertThat(partialResp.failedShards()).containsExactly(2);

            assertThatThrownBy(() -> coordinator.executeSearch(
                    null, "distributed", 10, "FULL_COMPOSITE",
                    DistributedSearchContracts.PartialFailurePolicy.REQUIRE_ALL, null, false))
                    .isInstanceOf(QueryCoordinatorService.PartialFailurePolicyViolationException.class);

            // 3. Control plane outage fails cleanly instead of hanging forever
            indexManagerDown.set(true);
            assertThatThrownBy(() -> coordinator.executeSearch(
                    null, "distributed", 10, "FULL_COMPOSITE",
                    DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, null, false))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            controlPlane.stop(0);
            for (ShardServer s : servers) {
                s.server().stop(0);
            }
        }
    }

    private ShardServer startMockShard(int shardId, String replicaId, List<SearchDocument> docs, Instant now)
            throws IOException {
        InMemorySearchIndex ram = new InMemorySearchIndex();
        ram.indexAll(docs);
        Path dir = tempDir.resolve("s-" + shardId);
        SegmentWriter.writeFromInMemoryIndex(
                dir, "seg-1", ram, Map.of(), PostingsCompressionMode.DELTA_VARINT, now.toEpochMilli());
        SegmentReader reader = SegmentReader.open(dir);

        SearchableSegment view = new SearchableSegment() {
            @Override
            public int liveDocCount() { return reader.docCount(); }
            @Override
            public int maxDocIdExclusive() { return reader.docCount(); }
            @Override
            public boolean isLive(int localDocId) { return localDocId >= 0 && localDocId < reader.docCount(); }
            @Override
            public long fieldTokenSum(IndexField field) { return reader.metadata().fieldTokenSums().getOrDefault(field, 0L); }
            @Override
            public int docLength(IndexField field, int localDocId) { return reader.docLength(field, localDocId); }
            @Override
            public int docFreq(IndexField field, String term) { return reader.docFreq(field, term); }
            @Override
            public Optional<PostingsCursor> liveCursor(IndexField field, String term) throws IOException {
                return reader.postingsCursor(field, term, null);
            }
            @Override
            public StoredDocumentInfo storedDocument(int localDocId) throws IOException {
                SearchDocument d = reader.readStoredDocument(localDocId);
                return new StoredDocumentInfo(localDocId, d.docId(), d.title(), d.body(), d.publishedAt(), d.inboundLinkCount());
            }
        };

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1024);
        server.createContext("/internal/shards/" + shardId + "/stats", ex -> {
            var req = mapper.readValue(ex.getRequestBody(), DistributedSearchContracts.ShardStatsRequest.class);
            ShardCorpusStats stats = GlobalCorpusStats.collectShardStats(List.of(view), new LinkedHashSet<>(req.analyzedTerms()));
            Map<String, Long> tokenSums = new HashMap<>();
            Map<String, Map<String, Integer>> dfs = new HashMap<>();
            for (IndexField f : IndexField.values()) {
                tokenSums.put(f.fieldName(), stats.fieldTokenSums().getOrDefault(f, 0L));
                dfs.put(f.fieldName(), stats.fieldTermDocFreqs().getOrDefault(f, Map.of()));
            }
            writeJson(ex, 200, new DistributedSearchContracts.ShardStatsResponse(
                    shardId, replicaId, 1L, stats.liveDocCount(), tokenSums, dfs, stats.anyFieldTermDocFreqs()));
        });

        server.createContext("/internal/shards/" + shardId + "/candidates", ex -> {
            var req = mapper.readValue(ex.getRequestBody(), DistributedSearchContracts.ShardCandidateRequest.class);
            Map<IndexField, Double> avg = new EnumMap<>(IndexField.class);
            Map<IndexField, Map<String, Integer>> dfs = new EnumMap<>(IndexField.class);
            for (IndexField f : IndexField.values()) {
                avg.put(f, req.globalStats().avgFieldLengths().getOrDefault(f.fieldName(), 0.0));
                dfs.put(f, req.globalStats().fieldTermDocFreqs().getOrDefault(f.fieldName(), Map.of()));
            }
            GlobalCorpusStats global = new GlobalCorpusStats(req.globalStats().totalDocuments(), avg, dfs, req.globalStats().anyFieldTermDocFreqs());
            RankedSearchEngine engine = new RankedSearchEngine(List.of(view), StandardAnalyzer.defaultAnalyzer(), null, Clock.fixed(now, ZoneOffset.UTC));
            SearchResult res = engine.search(req.rawQuery(), req.topK(), RankingProfile.fullComposite(), false, global);
            var hits = res.hits().stream()
                    .map(h -> new DistributedSearchContracts.CandidateHitDto(shardId, replicaId, h.docId(), h.score(), h.title(), h.snippet(), null))
                    .toList();
            writeJson(ex, 200, new DistributedSearchContracts.ShardCandidateResponse(shardId, replicaId, 1L, res.totalHits(), hits));
        });

        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return new ShardServer(shardId, replicaId, server);
    }

    private HttpServer startControlPlane(List<ShardServer> shards, AtomicBoolean down) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1024);
        server.createContext("/internal/cluster/routes", ex -> {
            if (down.get()) {
                writeJson(ex, 503, Map.of("error", "INDEX_MANAGER_DOWN"));
                return;
            }
            Map<Integer, List<DistributedSearchContracts.ReplicaEndpointInfo>> byShard = new LinkedHashMap<>();
            for (ShardServer s : shards) {
                byShard.put(s.shardId(), List.of(new DistributedSearchContracts.ReplicaEndpointInfo(
                        s.replicaId(), s.shardId(), "http://127.0.0.1:" + s.server().getAddress().getPort(), 1L, "HEALTHY")));
            }
            writeJson(ex, 200, new DistributedSearchContracts.ClusterShardRoutesResponse(byShard, Map.of(0, 1L, 1, 1L, 2, 1L)));
        });
        server.createContext("/internal/rank", ex -> {
            var req = mapper.readValue(ex.getRequestBody(), DistributedSearchContracts.RankMergeRequest.class);
            var sorted = req.shardCandidates().stream()
                    .sorted(Comparator.comparingDouble(DistributedSearchContracts.CandidateHitDto::score).reversed()
                            .thenComparing(DistributedSearchContracts.CandidateHitDto::docId))
                    .limit(req.topK())
                    .toList();
            writeJson(ex, 200, sorted);
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server;
    }

    private void writeJson(com.sun.net.httpserver.HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = mapper.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private record ShardServer(int shardId, String replicaId, HttpServer server) {}
}
