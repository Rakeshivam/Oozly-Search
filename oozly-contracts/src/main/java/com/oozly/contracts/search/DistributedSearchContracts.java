package com.oozly.contracts.search;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Distributed search, stats, candidate generation, ranking, and partial failure DTO contracts.
 */
public final class DistributedSearchContracts {

    private DistributedSearchContracts() {
    }

    public enum PartialFailurePolicy {
        ALLOW_PARTIAL,
        REQUIRE_ALL
    }

    public record ShardStatsRequest(String queryId, List<String> analyzedTerms) {
        public ShardStatsRequest {
            analyzedTerms = analyzedTerms == null ? List.of() : List.copyOf(analyzedTerms);
        }
    }

    public record ShardStatsResponse(
            int shardId,
            String replicaId,
            long generation,
            int liveDocCount,
            Map<String, Long> fieldTokenSums,
            Map<String, Map<String, Integer>> fieldTermDocFreqs,
            Map<String, Integer> anyFieldTermDocFreqs
    ) {
    }

    public record GlobalCorpusStatsDto(
            int totalDocuments,
            Map<String, Double> avgFieldLengths,
            Map<String, Map<String, Integer>> fieldTermDocFreqs,
            Map<String, Integer> anyFieldTermDocFreqs
    ) {
    }

    public record ShardCandidateRequest(
            String queryId,
            String rawQuery,
            int topK,
            String profileName,
            boolean includeExplanations,
            GlobalCorpusStatsDto globalStats
    ) {
    }

    public record CandidateHitDto(
            int shardId,
            String replicaId,
            String docId,
            double score,
            String title,
            String snippet,
            Object explanation,
            String url,
            String domain,
            Instant publishedAt,
            String source
    ) {
        public CandidateHitDto {
            source = (source == null || source.isBlank())
                    ? (shardId < 0 ? "LIVE_WEB" : "OOZLY_INDEX")
                    : source;
        }

        public CandidateHitDto(
                int shardId,
                String replicaId,
                String docId,
                double score,
                String title,
                String snippet,
                Object explanation,
                String url,
                String domain,
                Instant publishedAt
        ) {
            this(shardId, replicaId, docId, score, title, snippet, explanation, url, domain, publishedAt,
                    shardId < 0 ? "LIVE_WEB" : "OOZLY_INDEX");
        }

        public CandidateHitDto(
                int shardId,
                String replicaId,
                String docId,
                double score,
                String title,
                String snippet,
                Object explanation
        ) {
            this(shardId, replicaId, docId, score, title, snippet, explanation, null, null, null,
                    shardId < 0 ? "LIVE_WEB" : "OOZLY_INDEX");
        }
    }

    public record ShardCandidateResponse(
            int shardId,
            String replicaId,
            long generation,
            long totalHits,
            List<CandidateHitDto> candidates
    ) {
        public ShardCandidateResponse {
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }
    }

    public record RankMergeRequest(
            String queryId,
            int topK,
            List<CandidateHitDto> shardCandidates
    ) {
        public RankMergeRequest {
            shardCandidates = shardCandidates == null ? List.of() : List.copyOf(shardCandidates);
        }
    }

    public record DistributedSearchResponse(
            String queryId,
            String query,
            int topK,
            long totalHits,
            boolean partial,
            boolean cancelled,
            int expectedShards,
            int respondedShards,
            List<Integer> failedShards,
            Map<Integer, String> failureReasons,
            long tookMillis,
            List<CandidateHitDto> hits,
            int page,
            int pageSize,
            int totalPages,
            boolean liveAugmented,
            List<String> liveProviders,
            int autoSeededCount
    ) {
        public DistributedSearchResponse {
            failedShards = failedShards == null ? List.of() : List.copyOf(failedShards);
            failureReasons = failureReasons == null ? Map.of() : Map.copyOf(failureReasons);
            hits = hits == null ? List.of() : List.copyOf(hits);
            page = Math.max(1, page);
            pageSize = Math.max(1, pageSize);
            totalPages = Math.max(0, totalPages);
            liveProviders = liveProviders == null ? List.of() : List.copyOf(liveProviders);
            autoSeededCount = Math.max(0, autoSeededCount);
        }

        public DistributedSearchResponse(
                String queryId,
                String query,
                int topK,
                long totalHits,
                boolean partial,
                boolean cancelled,
                int expectedShards,
                int respondedShards,
                List<Integer> failedShards,
                Map<Integer, String> failureReasons,
                long tookMillis,
                List<CandidateHitDto> hits,
                int page,
                int pageSize,
                int totalPages
        ) {
            this(
                    queryId,
                    query,
                    topK,
                    totalHits,
                    partial,
                    cancelled,
                    expectedShards,
                    respondedShards,
                    failedShards,
                    failureReasons,
                    tookMillis,
                    hits,
                    page,
                    pageSize,
                    totalPages,
                    false,
                    List.of(),
                    0
            );
        }

        public DistributedSearchResponse(
                String queryId,
                String query,
                int topK,
                long totalHits,
                boolean partial,
                boolean cancelled,
                int expectedShards,
                int respondedShards,
                List<Integer> failedShards,
                Map<Integer, String> failureReasons,
                long tookMillis,
                List<CandidateHitDto> hits
        ) {
            this(
                    queryId,
                    query,
                    topK,
                    totalHits,
                    partial,
                    cancelled,
                    expectedShards,
                    respondedShards,
                    failedShards,
                    failureReasons,
                    tookMillis,
                    hits,
                    1,
                    Math.max(1, topK),
                    totalHits <= 0 || topK <= 0 ? 0 : (int) Math.ceil((double) totalHits / Math.max(1, topK)),
                    false,
                    List.of(),
                    0
            );
        }
    }

    public record DocumentMetadataLookupRequest(List<String> docIds) {
        public DocumentMetadataLookupRequest {
            docIds = docIds == null ? List.of() : List.copyOf(docIds);
        }
    }

    public record DocumentMetadataItem(
            String docId,
            String url,
            String domain,
            String metaDescription,
            Instant publishedAt
    ) {
    }

    public record DocumentMetadataLookupResponse(Map<String, DocumentMetadataItem> items) {
        public DocumentMetadataLookupResponse {
            items = items == null ? Map.of() : Map.copyOf(items);
        }
    }

    public record ReplicaRegistrationRequest(
            String replicaId,
            int shardId,
            String baseUrl,
            long loadedGeneration
    ) {
    }

    public record ReplicaEndpointInfo(
            String replicaId,
            int shardId,
            String baseUrl,
            long loadedGeneration,
            String status
    ) {
    }

    public record ClusterShardRoutesResponse(
            Map<Integer, List<ReplicaEndpointInfo>> healthyReplicasByShard,
            Map<Integer, Long> committedGenerationsByShard
    ) {
        public ClusterShardRoutesResponse {
            healthyReplicasByShard = healthyReplicasByShard == null ? Map.of() : Map.copyOf(healthyReplicasByShard);
            committedGenerationsByShard = committedGenerationsByShard == null ? Map.of() : Map.copyOf(committedGenerationsByShard);
        }
    }

    public record SuggestItem(
            String suggestion,
            String source,
            long frequency
    ) {
    }

    public record SuggestResponse(
            String query,
            List<SuggestItem> suggestions,
            long tookMillis
    ) {
        public SuggestResponse {
            suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
        }
    }

    public record QueryLatencyStats(
            double p50Ms,
            double p95Ms,
            double p99Ms,
            double avgMs,
            double maxMs,
            long sampleCount
    ) {
    }

    public record ZeroResultQueryStat(
            String query,
            long count,
            Instant lastSeenAt,
            String profile
    ) {
    }

    public record RecentQueryStat(
            String queryId,
            String query,
            String profile,
            long totalHits,
            long tookMillis,
            boolean partial,
            Instant executedAt
    ) {
    }

    public record QueryAnalyticsResponse(
            long totalQueries,
            long zeroResultQueries,
            double zeroResultRate,
            QueryLatencyStats latency,
            Map<String, Long> profileCounts,
            List<ZeroResultQueryStat> topZeroResultQueries,
            List<RecentQueryStat> recentQueries,
            Instant collectedAt
    ) {
        public QueryAnalyticsResponse {
            profileCounts = profileCounts == null ? Map.of() : Map.copyOf(profileCounts);
            topZeroResultQueries = topZeroResultQueries == null ? List.of() : List.copyOf(topZeroResultQueries);
            recentQueries = recentQueries == null ? List.of() : List.copyOf(recentQueries);
        }
    }
}
