package com.oozly.query;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.query.api.SearchController;
import com.oozly.query.service.AutoSeedClient;
import com.oozly.query.service.LiveWebDiscoveryService;
import com.oozly.query.service.MetadataEnrichmentClient;
import com.oozly.query.service.QueryAnalyticsService;
import com.oozly.query.service.QueryCoordinatorService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class HybridSearchAndEnrichmentTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void shouldEnrichShardHitsWithMetadataDiscoverLiveWebAndAutoSeedUrls() throws Exception {
        Instant now = Instant.parse("2026-12-12T12:00:00Z");
        String indexedUrl = "https://en.wikipedia.org/wiki/Prime_Minister_of_India";
        String indexedDocId = DocIdGenerator.fromCanonicalUrl(indexedUrl);

        List<String> seededUrls = new CopyOnWriteArrayList<>();
        AtomicBoolean failMetadata = new AtomicBoolean(false);

        HttpServer mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = mockServer.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;

        // 1. Mock index-manager routes + ranking merge + shard replica
        mockServer.createContext("/internal/cluster/routes", ex -> respondJson(ex, 200,
                new DistributedSearchContracts.ClusterShardRoutesResponse(
                        Map.of(
                                0, List.of(new DistributedSearchContracts.ReplicaEndpointInfo("rep-0", 0, baseUrl, 1L, "HEALTHY")),
                                1, List.of(new DistributedSearchContracts.ReplicaEndpointInfo("rep-1", 1, baseUrl, 1L, "HEALTHY")),
                                2, List.of(new DistributedSearchContracts.ReplicaEndpointInfo("rep-2", 2, baseUrl, 1L, "HEALTHY"))
                        ),
                        Map.of(0, 1L, 1, 1L, 2, 1L)
                )));

        for (int sid = 0; sid < 3; sid++) {
            final int shardId = sid;
            mockServer.createContext("/internal/shards/" + shardId + "/stats", ex -> respondJson(ex, 200,
                    new DistributedSearchContracts.ShardStatsResponse(
                            shardId, "rep-" + shardId, 1L, shardId == 0 ? 1 : 0,
                            Map.of("title", 4L, "headings", 2L, "body", 40L),
                            Map.of(), Map.of("prime", 1, "minist", 1, "india", 1))));

            mockServer.createContext("/internal/shards/" + shardId + "/candidates", ex -> {
                byte[] reqBytes = ex.getRequestBody().readAllBytes();
                DistributedSearchContracts.ShardCandidateRequest req = mapper.readValue(
                        reqBytes, DistributedSearchContracts.ShardCandidateRequest.class);
                List<DistributedSearchContracts.CandidateHitDto> hits =
                        (shardId == 0 && req.rawQuery().toLowerCase().contains("prime"))
                                ? List.of(new DistributedSearchContracts.CandidateHitDto(
                                        0, "rep-0", indexedDocId, 3.85,
                                        "Prime Minister of India - Wikipedia",
                                        "The prime minister of India is the head of government.",
                                        null))
                                : List.of();
                respondJson(ex, 200, new DistributedSearchContracts.ShardCandidateResponse(
                        shardId, "rep-" + shardId, 1L, hits.size(), hits));
            });
        }

        mockServer.createContext("/internal/rank", ex -> {
            DistributedSearchContracts.RankMergeRequest req = mapper.readValue(
                    ex.getRequestBody().readAllBytes(), DistributedSearchContracts.RankMergeRequest.class);
            respondJson(ex, 200, req.shardCandidates());
        });

        // 2. Mock document-processor metadata lookup
        mockServer.createContext("/internal/documents/metadata/lookup", ex -> {
            if (failMetadata.get()) {
                respondText(ex, 500, "{\"error\":\"down\"}");
                return;
            }
            respondJson(ex, 200, new DistributedSearchContracts.DocumentMetadataLookupResponse(Map.of(
                    indexedDocId,
                    new DistributedSearchContracts.DocumentMetadataItem(
                            indexedDocId,
                            indexedUrl,
                            "en.wikipedia.org",
                            "Constitutional head of government in India.",
                            now
                    )
            )));
        });

        // 3. Mock crawler-coordinator /api/v1/seeds
        mockServer.createContext("/api/v1/seeds", ex -> {
            JsonNode body = mapper.readTree(ex.getRequestBody().readAllBytes());
            for (JsonNode u : body.path("urls")) {
                seededUrls.add(u.asText());
            }
            respondText(ex, 200, "{\"accepted\":2,\"duplicates\":0,\"rejected\":0}");
        });

        // 4. Mock Wikipedia search & opensearch
        mockServer.createContext("/w/api.php", ex -> {
            String queryStr = ex.getRequestURI().getRawQuery();
            if (queryStr != null && queryStr.contains("opensearch")) {
                respondText(ex, 200, "[\"pri\",[\"Prime Minister of India\",\"Prime number\"]]");
                return;
            }
            respondText(ex, 200, """
                    {
                      "query": {
                        "search": [
                          {
                            "title": "Prime Minister of India",
                            "snippet": "Already indexed duplicate should be skipped",
                            "timestamp": "2026-12-10T10:00:00Z"
                          },
                          {
                            "title": "Narendra Modi",
                            "snippet": "Serving as the <span class=\\"searchmatch\\">prime</span> <span class=\\"searchmatch\\">minister</span> of <span class=\\"searchmatch\\">India</span> since 2014.",
                            "timestamp": "2026-12-11T08:00:00Z"
                          }
                        ]
                      }
                    }
                    """);
        });

        // 5. Mock DuckDuckGo IA
        mockServer.createContext("/ddg/", ex -> respondText(ex, 200, """
                {
                  "Heading": "PMIndia Official",
                  "AbstractURL": "https://www.pmindia.gov.in/",
                  "AbstractText": "Official portal of the Prime Minister of India.",
                  "Results": [
                    {
                      "FirstURL": "http://localhost:9999/should-be-blocked-by-ssrf",
                      "Text": "Unsafe Local Link"
                    }
                  ],
                  "RelatedTopics": []
                }
                """));

        // 6. Mock SearXNG (and verify StackOverflow / GitHub fail gracefully if returning 500)
        mockServer.createContext("/searx/search", ex -> respondText(ex, 200, """
                {
                  "results": [
                    {
                      "url": "https://www.india.gov.in/my-government/whos-who/prime-minister",
                      "title": "Prime Minister | National Portal of India",
                      "content": "Profile and official duties of the Prime Minister of India."
                    }
                  ]
                }
                """));
        mockServer.createContext("/se/search/advanced", ex -> respondText(ex, 500, "rate limited"));
        mockServer.createContext("/gh/search/repositories", ex -> respondText(ex, 500, "rate limited"));

        mockServer.start();
        try {
            QueryCoordinatorProperties props = new QueryCoordinatorProperties(
                    3, baseUrl, baseUrl,
                    Duration.ofSeconds(2), Duration.ofMillis(400), Duration.ofMillis(800),
                    baseUrl, baseUrl,
                    true, 3, 8, Duration.ofSeconds(2), true, 120,
                    baseUrl + "/searx", "", "",
                    baseUrl + "/w/api.php", baseUrl + "/ddg", baseUrl + "/se", baseUrl + "/gh"
            );

            RestClient restClient = buildRestClient(800);
            MetadataEnrichmentClient enrichment = new MetadataEnrichmentClient(props, restClient);
            LiveWebDiscoveryService discovery = new LiveWebDiscoveryService(
                    props, restClient, mapper, Clock.fixed(now, ZoneOffset.UTC));
            AutoSeedClient autoSeed = new AutoSeedClient(props, restClient, Clock.fixed(now, ZoneOffset.UTC));
            QueryAnalyticsService analytics = new QueryAnalyticsService(Clock.fixed(now, ZoneOffset.UTC));

            QueryCoordinatorService coordinator = new QueryCoordinatorService(
                    props, restClient, StandardAnalyzer.defaultAnalyzer(),
                    analytics, enrichment, discovery, autoSeed);

            // Execute hybrid search
            DistributedSearchContracts.DistributedSearchResponse response = coordinator.executeSearch(
                    "q-hybrid-1", "prime minister of india", 10, 1, 10,
                    null, null, null, "FULL_COMPOSITE",
                    DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, null, false);

            assertThat(response.liveAugmented()).isTrue();
            assertThat(response.liveProviders()).contains("wikipedia", "ddg", "searxng");
            assertThat(response.autoSeededCount()).isEqualTo(3);

            // Native Oozly shard hit should appear first with enriched URL & domain
            assertThat(response.hits()).hasSize(4);
            DistributedSearchContracts.CandidateHitDto first = response.hits().get(0);
            assertThat(first.shardId()).isEqualTo(0);
            assertThat(first.source()).isEqualTo("OOZLY_INDEX");
            assertThat(first.url()).isEqualTo(indexedUrl);
            assertThat(first.domain()).isEqualTo("en.wikipedia.org");
            assertThat(first.publishedAt()).isEqualTo(now);

            // Live web hits should strip HTML tags, deduplicate indexedUrl, and reject localhost URLs
            List<String> allUrls = response.hits().stream().map(DistributedSearchContracts.CandidateHitDto::url).toList();
            assertThat(allUrls).containsExactlyInAnyOrder(
                    indexedUrl,
                    "https://en.wikipedia.org/wiki/Narendra_Modi",
                    "https://www.pmindia.gov.in/",
                    "https://www.india.gov.in/my-government/whos-who/prime-minister"
            );
            assertThat(response.hits().stream()
                    .filter(h -> "LIVE_WEB".equals(h.source()))
                    .map(DistributedSearchContracts.CandidateHitDto::snippet))
                    .noneMatch(s -> s.contains("<span"));

            // Wait briefly for async seed HTTP post
            long deadline = System.currentTimeMillis() + 2000;
            while (seededUrls.size() < 3 && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }
            assertThat(seededUrls).containsExactlyInAnyOrder(
                    "https://en.wikipedia.org/wiki/Narendra_Modi",
                    "https://www.pmindia.gov.in/",
                    "https://www.india.gov.in/my-government/whos-who/prime-minister"
            );
            assertThat(seededUrls).noneMatch(u -> u.contains("localhost"));

            // Verify enriched domain filter works on shard hits + live hits
            DistributedSearchContracts.DistributedSearchResponse domainScoped = coordinator.executeSearch(
                    "q-domain-1", "prime minister", 10, 1, 10,
                    "pmindia.gov.in", null, null, "FULL_COMPOSITE",
                    DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, null, false);
            assertThat(domainScoped.hits())
                    .extracting(DistributedSearchContracts.CandidateHitDto::url)
                    .containsExactly("https://www.pmindia.gov.in/");

            // Verify fail-open when document-processor metadata returns 500
            failMetadata.set(true);
            DistributedSearchContracts.DistributedSearchResponse degradedMeta = coordinator.executeSearch(
                    "q-failopen-1", "prime minister", 10, 1, 10,
                    null, null, null, "FULL_COMPOSITE",
                    DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, null, false);
            assertThat(degradedMeta.hits()).isNotEmpty();

            // Verify SearchController suggest deduplicates local history and merges live OpenSearch suggestions
            SearchController controller = new SearchController(coordinator, analytics, discovery);
            var suggestResp = controller.suggest("pri", 5).getBody();
            assertThat(suggestResp).isNotNull();
            assertThat(suggestResp.suggestions())
                    .extracting(DistributedSearchContracts.SuggestItem::suggestion)
                    .containsExactly("prime minister", "prime minister of india", "Prime number");

            // Verify ALLOW_PARTIAL serves live web results even if index-manager is down
            mockServer.removeContext("/internal/cluster/routes");
            DistributedSearchContracts.DistributedSearchResponse imDownResp = coordinator.executeSearch(
                    "q-im-down", "prime minister of india", 10, 1, 10,
                    null, null, null, "FULL_COMPOSITE",
                    DistributedSearchContracts.PartialFailurePolicy.ALLOW_PARTIAL, null, false);
            assertThat(imDownResp.partial()).isTrue();
            assertThat(imDownResp.respondedShards()).isEqualTo(0);
            assertThat(imDownResp.liveAugmented()).isTrue();
            assertThat(imDownResp.hits()).isNotEmpty();
        } finally {
            mockServer.stop(0);
        }
    }

    @Test
    void shouldKeepLiveDiscoveryDisabledOnLegacyPropertiesConstructor() {
        QueryCoordinatorProperties legacy = new QueryCoordinatorProperties(
                3, "http://localhost:8085", "http://localhost:8087",
                Duration.ofMillis(500), Duration.ofMillis(200), Duration.ofMillis(300));
        assertThat(legacy.liveDiscoveryEnabled()).isFalse();
        assertThat(AutoSeedClient.cleanPublicHttpUrl("http://127.0.0.1:8080/admin")).isNull();
        assertThat(AutoSeedClient.cleanPublicHttpUrl("http://192.168.1.5/test")).isNull();
        assertThat(AutoSeedClient.cleanPublicHttpUrl("https://example.com/page#sec")).isEqualTo("https://example.com/page");
    }

    private RestClient buildRestClient(int readTimeoutMs) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(400);
        rf.setReadTimeout(readTimeoutMs);
        return RestClient.builder().requestFactory(rf).build();
    }

    private void respondJson(com.sun.net.httpserver.HttpExchange ex, int status, Object payload) throws IOException {
        respondText(ex, status, mapper.writeValueAsString(payload));
    }

    private void respondText(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
