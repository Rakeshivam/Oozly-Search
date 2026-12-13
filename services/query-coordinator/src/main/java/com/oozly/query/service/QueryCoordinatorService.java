package com.oozly.query.service;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.core.model.IndexField;
import com.oozly.core.query.Query;
import com.oozly.core.query.QueryParser;
import com.oozly.query.QueryCoordinatorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Distributed 2-phase query coordinator implementing parallel shard requests, global BM25
 * statistics merging, transparent replica failover, timeouts, partial failure policies, and cancellation.
 */
@Service
public class QueryCoordinatorService {

    private static final Logger log = LoggerFactory.getLogger(QueryCoordinatorService.class);
    private static final ParameterizedTypeReference<List<DistributedSearchContracts.CandidateHitDto>> HIT_LIST_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final QueryCoordinatorProperties properties;
    private final RestClient restClient;
    private final QueryParser queryParser;
    private final QueryAnalyticsService analyticsService;
    private final MetadataEnrichmentClient metadataEnrichmentClient;
    private final LiveWebDiscoveryService liveWebDiscoveryService;
    private final AutoSeedClient autoSeedClient;
    private final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentHashMap<String, InFlightContext> activeQueries = new ConcurrentHashMap<>();

    public QueryCoordinatorService(
            QueryCoordinatorProperties properties,
            RestClient restClient,
            TextAnalyzer queryAnalyzer
    ) {
        this(properties, restClient, queryAnalyzer, new QueryAnalyticsService(), null, null, null);
    }

    public QueryCoordinatorService(
            QueryCoordinatorProperties properties,
            RestClient restClient,
            TextAnalyzer queryAnalyzer,
            QueryAnalyticsService analyticsService
    ) {
        this(properties, restClient, queryAnalyzer, analyticsService, null, null, null);
    }

    @Autowired
    public QueryCoordinatorService(
            QueryCoordinatorProperties properties,
            RestClient restClient,
            TextAnalyzer queryAnalyzer,
            QueryAnalyticsService analyticsService,
            MetadataEnrichmentClient metadataEnrichmentClient,
            LiveWebDiscoveryService liveWebDiscoveryService,
            AutoSeedClient autoSeedClient
    ) {
        this.properties = properties;
        this.restClient = restClient;
        this.queryParser = new QueryParser(queryAnalyzer);
        this.analyticsService = analyticsService != null ? analyticsService : new QueryAnalyticsService();
        this.metadataEnrichmentClient = metadataEnrichmentClient;
        this.liveWebDiscoveryService = liveWebDiscoveryService;
        this.autoSeedClient = autoSeedClient;
    }

    public DistributedSearchContracts.DistributedSearchResponse executeSearch(
            String queryId,
            String rawQuery,
            int topK,
            String profileName,
            DistributedSearchContracts.PartialFailurePolicy partialPolicy,
            Duration timeoutOverride,
            boolean includeExplanations
    ) {
        int effectivePageSize = topK > 0 ? topK : 10;
        return executeSearch(
                queryId,
                rawQuery,
                topK,
                1,
                effectivePageSize,
                null,
                null,
                null,
                profileName,
                partialPolicy,
                timeoutOverride,
                includeExplanations
        );
    }

    public DistributedSearchContracts.DistributedSearchResponse executeSearch(
            String queryId,
            String rawQuery,
            int topK,
            int page,
            int pageSize,
            String domainFilter,
            Instant dateFrom,
            Instant dateTo,
            String profileName,
            DistributedSearchContracts.PartialFailurePolicy partialPolicy,
            Duration timeoutOverride,
            boolean includeExplanations
    ) {
        String effectiveQueryId = (queryId == null || queryId.isBlank()) ? UUID.randomUUID().toString() : queryId;
        Duration totalBudget = timeoutOverride != null ? timeoutOverride : properties.defaultTimeout();
        long startNanos = System.nanoTime();
        long deadlineNanos = startNanos + totalBudget.toNanos();

        int boundedPage = Math.max(1, page);
        int boundedPageSize = Math.max(1, Math.min(50, pageSize));
        boolean hasFilter = (domainFilter != null && !domainFilter.isBlank()) || dateFrom != null || dateTo != null;
        int requestedWindow = topK > 0 ? Math.max(topK, boundedPage * boundedPageSize) : (boundedPage * boundedPageSize);
        int fetchTopK = hasFilter ? Math.min(200, Math.max(requestedWindow * 4, 40)) : Math.min(200, requestedWindow);

        Query parsed = queryParser.parse(rawQuery);
        if (parsed instanceof Query.MatchNoneQuery || (topK <= 0 && boundedPageSize <= 0)) {
            return new DistributedSearchContracts.DistributedSearchResponse(
                    effectiveQueryId, rawQuery, Math.max(0, topK), 0L, false, false,
                    properties.logicalShards(), properties.logicalShards(), List.of(), Map.of(),
                    0L, List.of(), boundedPage, boundedPageSize, 0);
        }

        List<String> analyzedTerms = extractPositiveTerms(parsed);
        DistributedSearchContracts.ClusterShardRoutesResponse routes = null;
        String routesError = null;
        try {
            routes = fetchClusterRoutes();
        } catch (RuntimeException ex) {
            if (!properties.liveDiscoveryEnabled()
                    || partialPolicy == DistributedSearchContracts.PartialFailurePolicy.REQUIRE_ALL) {
                throw ex;
            }
            routesError = ex.getMessage() != null ? ex.getMessage() : "Index manager unreachable";
            log.warn("Index manager unreachable under ALLOW_PARTIAL; falling back to live discovery: {}", routesError);
        }

        if (routes == null) {
            List<Integer> failedAll = new ArrayList<>();
            Map<Integer, String> reasonsAll = new LinkedHashMap<>();
            for (int sid = 0; sid < properties.logicalShards(); sid++) {
                failedAll.add(sid);
                reasonsAll.put(sid, routesError);
            }
            return finalizeWithOptionalLiveDiscovery(
                    effectiveQueryId, rawQuery, requestedWindow, boundedPage, boundedPageSize,
                    domainFilter, dateFrom, dateTo, profileName, startNanos,
                    0, failedAll, reasonsAll, List.of(), 0L
            );
        }

        InFlightContext ctx = new InFlightContext(routes);
        activeQueries.put(effectiveQueryId, ctx);

        try {
            // Phase 1: Parallel Shard Stats collection for global BM25 / BM25F IDF & avgdl
            Map<Integer, ShardStatsOutcome> statsResults = collectStatsInParallel(
                    effectiveQueryId, analyzedTerms, routes, ctx, deadlineNanos);
            checkCancelled(ctx, effectiveQueryId);

            DistributedSearchContracts.GlobalCorpusStatsDto globalStats = mergeGlobalStats(statsResults);

            // Phase 2: Parallel Candidate Generation across shards with replica failover
            Map<Integer, ShardCandidatesOutcome> candResults = collectCandidatesInParallel(
                    effectiveQueryId, rawQuery, fetchTopK, profileName, includeExplanations,
                    globalStats, routes, ctx, deadlineNanos);
            checkCancelled(ctx, effectiveQueryId);

            List<Integer> failedShards = new ArrayList<>();
            Map<Integer, String> failureReasons = new LinkedHashMap<>();
            List<DistributedSearchContracts.CandidateHitDto> allCandidates = new ArrayList<>();
            long totalHits = 0L;
            int respondedShards = 0;

            for (int shardId = 0; shardId < properties.logicalShards(); shardId++) {
                ShardCandidatesOutcome outcome = candResults.get(shardId);
                if (outcome != null && outcome.response() != null) {
                    respondedShards++;
                    totalHits += outcome.response().totalHits();
                    allCandidates.addAll(outcome.response().candidates());
                } else {
                    failedShards.add(shardId);
                    failureReasons.put(shardId, outcome != null ? outcome.error() : "No response");
                }
            }

            if (!failedShards.isEmpty() && partialPolicy == DistributedSearchContracts.PartialFailurePolicy.REQUIRE_ALL) {
                propagateCancellation(effectiveQueryId, routes);
                throw new PartialFailurePolicyViolationException(
                        "Required all " + properties.logicalShards() + " shards, but failed: " + failureReasons);
            }

            // Phase 3: Global Top-K Merging via Ranking Service
            List<DistributedSearchContracts.CandidateHitDto> mergedTopK = allCandidates.isEmpty()
                    ? List.of()
                    : invokeRankingService(effectiveQueryId, fetchTopK, allCandidates);

            List<DistributedSearchContracts.CandidateHitDto> enrichedHits = metadataEnrichmentClient != null
                    ? metadataEnrichmentClient.enrichHits(mergedTopK)
                    : mergedTopK;

            List<DistributedSearchContracts.CandidateHitDto> filtered = filterAndEnrichHits(
                    enrichedHits, domainFilter, dateFrom, dateTo);

            long effectiveTotalHits = hasFilter ? filtered.size() : totalHits;
            return finalizeWithOptionalLiveDiscovery(
                    effectiveQueryId, rawQuery, requestedWindow, boundedPage, boundedPageSize,
                    domainFilter, dateFrom, dateTo, profileName, startNanos,
                    respondedShards, failedShards, failureReasons, filtered, effectiveTotalHits
            );
        } finally {
            activeQueries.remove(effectiveQueryId);
        }
    }

    private DistributedSearchContracts.DistributedSearchResponse finalizeWithOptionalLiveDiscovery(
            String effectiveQueryId,
            String rawQuery,
            int requestedWindow,
            int boundedPage,
            int boundedPageSize,
            String domainFilter,
            Instant dateFrom,
            Instant dateTo,
            String profileName,
            long startNanos,
            int respondedShards,
            List<Integer> failedShards,
            Map<Integer, String> failureReasons,
            List<DistributedSearchContracts.CandidateHitDto> filtered,
            long baseTotalHits
    ) {
        int fromIndex = Math.min(filtered.size(), (boundedPage - 1) * boundedPageSize);
        int toIndex = Math.min(filtered.size(), fromIndex + boundedPageSize);
        List<DistributedSearchContracts.CandidateHitDto> pagedHits = new ArrayList<>(filtered.subList(fromIndex, toIndex));

        long effectiveTotalHits = baseTotalHits;
        boolean liveAugmented = false;
        List<String> liveProviders = List.of();
        int autoSeededCount = 0;

        if (shouldAugmentWithLiveWeb(boundedPage, filtered.size(), dateFrom, dateTo)) {
            LiveWebDiscoveryService.LiveDiscoveryOutcome liveOutcome = liveWebDiscoveryService.discover(
                    rawQuery,
                    domainFilter,
                    Math.max(boundedPageSize, properties.maxLiveResults())
            );
            if (!liveOutcome.hits().isEmpty()) {
                Set<String> seenKeys = new LinkedHashSet<>();
                for (DistributedSearchContracts.CandidateHitDto existing : filtered) {
                    if (existing.docId() != null) {
                        seenKeys.add(existing.docId());
                    }
                    if (existing.url() != null && !existing.url().isBlank()) {
                        seenKeys.add(existing.url().trim());
                    }
                }

                List<String> urlsToAutoSeed = new ArrayList<>();
                int addedLive = 0;
                for (DistributedSearchContracts.CandidateHitDto liveHit : liveOutcome.hits()) {
                    String docKey = liveHit.docId();
                    String urlKey = liveHit.url() != null ? liveHit.url().trim() : "";
                    if ((docKey != null && seenKeys.contains(docKey))
                            || (!urlKey.isEmpty() && seenKeys.contains(urlKey))) {
                        continue;
                    }
                    if (docKey != null) {
                        seenKeys.add(docKey);
                    }
                    if (!urlKey.isEmpty()) {
                        seenKeys.add(urlKey);
                        urlsToAutoSeed.add(urlKey);
                    }
                    if (pagedHits.size() < boundedPageSize) {
                        pagedHits.add(liveHit);
                    }
                    addedLive++;
                }
                if (addedLive > 0) {
                    liveAugmented = true;
                    liveProviders = liveOutcome.providers();
                    effectiveTotalHits = Math.max(effectiveTotalHits + addedLive, pagedHits.size());
                    if (autoSeedClient != null) {
                        autoSeededCount = autoSeedClient.enqueueAsync(urlsToAutoSeed);
                    }
                }
            }
        }

        int totalPages = effectiveTotalHits == 0L
                ? 0
                : (int) Math.ceil((double) effectiveTotalHits / boundedPageSize);

        long tookMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        boolean partial = !failedShards.isEmpty();
        analyticsService.recordQuery(effectiveQueryId, rawQuery, profileName, effectiveTotalHits, tookMillis, partial);
        return new DistributedSearchContracts.DistributedSearchResponse(
                effectiveQueryId,
                rawQuery,
                requestedWindow,
                effectiveTotalHits,
                partial,
                false,
                properties.logicalShards(),
                respondedShards,
                failedShards,
                failureReasons,
                tookMillis,
                pagedHits,
                boundedPage,
                boundedPageSize,
                totalPages,
                liveAugmented,
                liveProviders,
                autoSeededCount
        );
    }

    public boolean cancelQuery(String queryId) {
        InFlightContext ctx = activeQueries.get(queryId);
        if (ctx == null) {
            return false;
        }
        ctx.cancelled().set(true);
        for (CompletableFuture<?> future : ctx.futures()) {
            future.cancel(true);
        }
        propagateCancellation(queryId, ctx.routes());
        return true;
    }

    private Map<Integer, ShardStatsOutcome> collectStatsInParallel(
            String queryId,
            List<String> analyzedTerms,
            DistributedSearchContracts.ClusterShardRoutesResponse routes,
            InFlightContext ctx,
            long deadlineNanos
    ) {
        Map<Integer, CompletableFuture<ShardStatsOutcome>> futures = new LinkedHashMap<>();
        for (int shardId = 0; shardId < properties.logicalShards(); shardId++) {
            final int sid = shardId;
            List<DistributedSearchContracts.ReplicaEndpointInfo> replicas =
                    routes.healthyReplicasByShard().getOrDefault(sid, List.of());

            CompletableFuture<ShardStatsOutcome> future = CompletableFuture.supplyAsync(() -> {
                if (ctx.cancelled().get()) {
                    return new ShardStatsOutcome(null, "Query cancelled");
                }
                if (replicas.isEmpty()) {
                    return new ShardStatsOutcome(null, "No healthy replicas for shard " + sid);
                }
                String lastError = "Unknown error";
                for (DistributedSearchContracts.ReplicaEndpointInfo replica : replicas) {
                    if (ctx.cancelled().get()) {
                        return new ShardStatsOutcome(null, "Query cancelled");
                    }
                    try {
                        DistributedSearchContracts.ShardStatsResponse stats = restClient.post()
                                .uri(replica.baseUrl() + "/internal/shards/{shardId}/stats", sid)
                                .body(new DistributedSearchContracts.ShardStatsRequest(queryId, analyzedTerms))
                                .retrieve()
                                .body(DistributedSearchContracts.ShardStatsResponse.class);
                        return new ShardStatsOutcome(stats, null);
                    } catch (Exception ex) {
                        lastError = replica.replicaId() + ": " + ex.getMessage();
                        log.debug("Stats failover on shard {} replica {}: {}", sid, replica.replicaId(), ex.getMessage());
                    }
                }
                return new ShardStatsOutcome(null, lastError);
            }, virtualExecutor);

            ctx.futures().add(future);
            futures.put(sid, future);
        }

        Map<Integer, ShardStatsOutcome> results = new LinkedHashMap<>();
        for (Map.Entry<Integer, CompletableFuture<ShardStatsOutcome>> entry : futures.entrySet()) {
            long remMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            try {
                results.put(entry.getKey(), entry.getValue().get(remMillis, TimeUnit.MILLISECONDS));
            } catch (Exception ex) {
                entry.getValue().cancel(true);
                results.put(entry.getKey(), new ShardStatsOutcome(null, "Timeout: " + ex.getMessage()));
            }
        }
        return results;
    }

    private Map<Integer, ShardCandidatesOutcome> collectCandidatesInParallel(
            String queryId,
            String rawQuery,
            int topK,
            String profileName,
            boolean includeExplanations,
            DistributedSearchContracts.GlobalCorpusStatsDto globalStats,
            DistributedSearchContracts.ClusterShardRoutesResponse routes,
            InFlightContext ctx,
            long deadlineNanos
    ) {
        Map<Integer, CompletableFuture<ShardCandidatesOutcome>> futures = new LinkedHashMap<>();
        for (int shardId = 0; shardId < properties.logicalShards(); shardId++) {
            final int sid = shardId;
            List<DistributedSearchContracts.ReplicaEndpointInfo> replicas =
                    routes.healthyReplicasByShard().getOrDefault(sid, List.of());

            CompletableFuture<ShardCandidatesOutcome> future = CompletableFuture.supplyAsync(() -> {
                if (ctx.cancelled().get()) {
                    return new ShardCandidatesOutcome(null, "Query cancelled");
                }
                if (replicas.isEmpty()) {
                    return new ShardCandidatesOutcome(null, "No healthy replicas for shard " + sid);
                }
                String lastError = "Unknown error";
                for (DistributedSearchContracts.ReplicaEndpointInfo replica : replicas) {
                    if (ctx.cancelled().get()) {
                        return new ShardCandidatesOutcome(null, "Query cancelled");
                    }
                    try {
                        DistributedSearchContracts.ShardCandidateResponse resp = restClient.post()
                                .uri(replica.baseUrl() + "/internal/shards/{shardId}/candidates", sid)
                                .body(new DistributedSearchContracts.ShardCandidateRequest(
                                        queryId, rawQuery, topK, profileName, includeExplanations, globalStats))
                                .retrieve()
                                .body(DistributedSearchContracts.ShardCandidateResponse.class);
                        return new ShardCandidatesOutcome(resp, null);
                    } catch (Exception ex) {
                        lastError = replica.replicaId() + ": " + ex.getMessage();
                        log.debug("Candidate failover on shard {} replica {}: {}", sid, replica.replicaId(), ex.getMessage());
                    }
                }
                return new ShardCandidatesOutcome(null, lastError);
            }, virtualExecutor);

            ctx.futures().add(future);
            futures.put(sid, future);
        }

        Map<Integer, ShardCandidatesOutcome> results = new LinkedHashMap<>();
        for (Map.Entry<Integer, CompletableFuture<ShardCandidatesOutcome>> entry : futures.entrySet()) {
            long remMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            try {
                results.put(entry.getKey(), entry.getValue().get(remMillis, TimeUnit.MILLISECONDS));
            } catch (Exception ex) {
                entry.getValue().cancel(true);
                results.put(entry.getKey(), new ShardCandidatesOutcome(null, "Timeout: " + ex.getMessage()));
            }
        }
        return results;
    }

    private DistributedSearchContracts.ClusterShardRoutesResponse fetchClusterRoutes() {
        return restClient.get()
                .uri(properties.indexManagerBaseUrl() + "/internal/cluster/routes")
                .retrieve()
                .body(DistributedSearchContracts.ClusterShardRoutesResponse.class);
    }

    private List<DistributedSearchContracts.CandidateHitDto> invokeRankingService(
            String queryId,
            int topK,
            List<DistributedSearchContracts.CandidateHitDto> candidates
    ) {
        return restClient.post()
                .uri(properties.rankingServiceBaseUrl() + "/internal/rank")
                .body(new DistributedSearchContracts.RankMergeRequest(queryId, topK, candidates))
                .retrieve()
                .body(HIT_LIST_TYPE);
    }

    private void propagateCancellation(String queryId, DistributedSearchContracts.ClusterShardRoutesResponse routes) {
        if (routes == null) {
            return;
        }
        for (Map.Entry<Integer, List<DistributedSearchContracts.ReplicaEndpointInfo>> entry :
                routes.healthyReplicasByShard().entrySet()) {
            int sid = entry.getKey();
            for (DistributedSearchContracts.ReplicaEndpointInfo replica : entry.getValue()) {
                virtualExecutor.submit(() -> {
                    try {
                        restClient.post()
                                .uri(replica.baseUrl() + "/internal/shards/{shardId}/cancel/{queryId}", sid, queryId)
                                .retrieve()
                                .toBodilessEntity();
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }

    private static List<DistributedSearchContracts.CandidateHitDto> filterAndEnrichHits(
            List<DistributedSearchContracts.CandidateHitDto> hits,
            String domainFilter,
            Instant dateFrom,
            Instant dateTo
    ) {
        String cleanDomain = domainFilter == null ? "" : domainFilter.trim().toLowerCase(Locale.ROOT);
        List<DistributedSearchContracts.CandidateHitDto> result = new ArrayList<>(hits.size());
        for (DistributedSearchContracts.CandidateHitDto hit : hits) {
            String resolvedDomain = hit.domain();
            if ((resolvedDomain == null || resolvedDomain.isBlank()) && hit.url() != null && !hit.url().isBlank()) {
                try {
                    resolvedDomain = URI.create(hit.url()).getHost();
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (!cleanDomain.isEmpty()) {
                if (resolvedDomain == null) {
                    continue;
                }
                String lower = resolvedDomain.toLowerCase(Locale.ROOT);
                if (!lower.equals(cleanDomain) && !lower.endsWith("." + cleanDomain)) {
                    continue;
                }
            }
            if (dateFrom != null && (hit.publishedAt() == null || hit.publishedAt().isBefore(dateFrom))) {
                continue;
            }
            if (dateTo != null && (hit.publishedAt() == null || hit.publishedAt().isAfter(dateTo))) {
                continue;
            }
            result.add(new DistributedSearchContracts.CandidateHitDto(
                    hit.shardId(),
                    hit.replicaId(),
                    hit.docId(),
                    hit.score(),
                    hit.title(),
                    hit.snippet(),
                    hit.explanation(),
                    hit.url(),
                    resolvedDomain,
                    hit.publishedAt()
            ));
        }
        return result;
    }

    private boolean shouldAugmentWithLiveWeb(int boundedPage, int localFilteredCount, Instant dateFrom, Instant dateTo) {
        return liveWebDiscoveryService != null
                && properties.liveDiscoveryEnabled()
                && boundedPage == 1
                && dateFrom == null
                && dateTo == null
                && localFilteredCount < properties.minLocalHitsBeforeLiveFallback();
    }

    private static void checkCancelled(InFlightContext ctx, String queryId) {
        if (ctx.cancelled().get()) {
            throw new QueryCancelledByClientException("Query cancelled: " + queryId);
        }
    }

    private static DistributedSearchContracts.GlobalCorpusStatsDto mergeGlobalStats(
            Map<Integer, ShardStatsOutcome> outcomes
    ) {
        int totalDocs = 0;
        Map<String, Long> tokenSums = new HashMap<>();
        Map<String, Map<String, Integer>> fieldDfs = new HashMap<>();
        for (IndexField field : IndexField.values()) {
            tokenSums.put(field.fieldName(), 0L);
            fieldDfs.put(field.fieldName(), new HashMap<>());
        }
        Map<String, Integer> anyDfs = new HashMap<>();

        for (ShardStatsOutcome outcome : outcomes.values()) {
            DistributedSearchContracts.ShardStatsResponse stats = outcome.response();
            if (stats == null) {
                continue;
            }
            totalDocs += stats.liveDocCount();
            for (IndexField field : IndexField.values()) {
                String fname = field.fieldName();
                tokenSums.merge(fname, stats.fieldTokenSums().getOrDefault(fname, 0L), Long::sum);
                Map<String, Integer> shardTerms = stats.fieldTermDocFreqs().getOrDefault(fname, Map.of());
                Map<String, Integer> mergedTerms = fieldDfs.get(fname);
                for (Map.Entry<String, Integer> e : shardTerms.entrySet()) {
                    mergedTerms.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
            for (Map.Entry<String, Integer> e : stats.anyFieldTermDocFreqs().entrySet()) {
                anyDfs.merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }

        Map<String, Double> avgLengths = new HashMap<>();
        for (IndexField field : IndexField.values()) {
            String fname = field.fieldName();
            long sum = tokenSums.getOrDefault(fname, 0L);
            avgLengths.put(fname, totalDocs == 0 ? 0.0 : (double) sum / totalDocs);
        }
        return new DistributedSearchContracts.GlobalCorpusStatsDto(totalDocs, avgLengths, fieldDfs, anyDfs);
    }

    private static List<String> extractPositiveTerms(Query query) {
        Set<String> terms = new LinkedHashSet<>();
        collectTerms(query, terms);
        return new ArrayList<>(terms);
    }

    private static void collectTerms(Query query, Set<String> terms) {
        if (query instanceof Query.TermQuery tq) {
            terms.add(tq.analyzedTerm());
        } else if (query instanceof Query.PhraseQuery pq) {
            for (Query.PhraseQuery.PhraseTerm pt : pq.terms()) {
                terms.add(pt.analyzedTerm());
            }
        } else if (query instanceof Query.BooleanQuery bq) {
            for (Query.BooleanQuery.BooleanClause c : bq.clauses()) {
                if (c.occur() != Query.BooleanQuery.Occur.MUST_NOT) {
                    collectTerms(c.query(), terms);
                }
            }
        }
    }

    private record ShardStatsOutcome(DistributedSearchContracts.ShardStatsResponse response, String error) {
    }

    private record ShardCandidatesOutcome(DistributedSearchContracts.ShardCandidateResponse response, String error) {
    }

    private record InFlightContext(
            DistributedSearchContracts.ClusterShardRoutesResponse routes,
            AtomicBoolean cancelled,
            List<CompletableFuture<?>> futures
    ) {
        InFlightContext(DistributedSearchContracts.ClusterShardRoutesResponse routes) {
            this(routes, new AtomicBoolean(false), Collections.synchronizedList(new ArrayList<>()));
        }
    }

    public static final class PartialFailurePolicyViolationException extends RuntimeException {
        public PartialFailurePolicyViolationException(String message) {
            super(message);
        }
    }

    public static final class QueryCancelledByClientException extends RuntimeException {
        public QueryCancelledByClientException(String message) {
            super(message);
        }
    }
}
