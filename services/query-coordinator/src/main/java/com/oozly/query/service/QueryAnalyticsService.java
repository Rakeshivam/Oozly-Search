package com.oozly.query.service;

import com.oozly.contracts.search.DistributedSearchContracts;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe bounded telemetry and query prefix suggestion store for distributed search queries.
 */
@Service
public class QueryAnalyticsService {

    private static final int MAX_RECENT_QUERIES = 100;
    private static final int MAX_LATENCY_SAMPLES = 2000;
    private static final int MAX_TRACKED_DISTINCT_QUERIES = 1000;

    private final Clock clock;
    private final AtomicLong totalQueries = new AtomicLong();
    private final AtomicLong zeroResultQueries = new AtomicLong();
    private final ConcurrentHashMap<String, AtomicLong> profileCounts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, QueryStatsBucket> positiveQueryBuckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, QueryStatsBucket> zeroQueryBuckets = new ConcurrentHashMap<>();
    private final Deque<DistributedSearchContracts.RecentQueryStat> recentQueries = new ArrayDeque<>(MAX_RECENT_QUERIES);
    private final long[] latencyRing = new long[MAX_LATENCY_SAMPLES];
    private int latencyCursor = 0;
    private int latencyCount = 0;

    public QueryAnalyticsService() {
        this(Clock.systemUTC());
    }

    @Autowired
    public QueryAnalyticsService(Clock clock) {
        this.clock = clock;
    }

    public void recordQuery(
            String queryId,
            String rawQuery,
            String profile,
            long totalHits,
            long tookMillis,
            boolean partial
    ) {
        Instant now = clock.instant();
        String normalized = rawQuery == null ? "" : rawQuery.trim();
        String effectiveProfile = (profile == null || profile.isBlank()) ? "FULL_COMPOSITE" : profile;

        totalQueries.incrementAndGet();
        profileCounts.computeIfAbsent(effectiveProfile, ignored -> new AtomicLong()).incrementAndGet();

        if (!normalized.isEmpty()) {
            if (totalHits == 0L) {
                zeroResultQueries.incrementAndGet();
                recordBucket(zeroQueryBuckets, normalized, effectiveProfile, now);
            } else {
                recordBucket(positiveQueryBuckets, normalized, effectiveProfile, now);
            }
        }

        synchronized (this) {
            latencyRing[latencyCursor] = Math.max(0L, tookMillis);
            latencyCursor = (latencyCursor + 1) % MAX_LATENCY_SAMPLES;
            latencyCount = Math.min(MAX_LATENCY_SAMPLES, latencyCount + 1);

            if (recentQueries.size() >= MAX_RECENT_QUERIES) {
                recentQueries.removeLast();
            }
            recentQueries.addFirst(new DistributedSearchContracts.RecentQueryStat(
                    queryId,
                    normalized,
                    effectiveProfile,
                    totalHits,
                    Math.max(0L, tookMillis),
                    partial,
                    now
            ));
        }
    }

    public DistributedSearchContracts.SuggestResponse suggest(String prefix, int limit) {
        long start = System.nanoTime();
        String normalizedPrefix = prefix == null ? "" : prefix.trim().toLowerCase(Locale.ROOT);
        int boundedLimit = Math.max(1, Math.min(20, limit));

        if (normalizedPrefix.isEmpty()) {
            return new DistributedSearchContracts.SuggestResponse("", List.of(), 0L);
        }

        List<QueryStatsBucket> prefixMatches = new ArrayList<>();
        List<QueryStatsBucket> containsMatches = new ArrayList<>();

        for (QueryStatsBucket bucket : positiveQueryBuckets.values()) {
            String lower = bucket.query.toLowerCase(Locale.ROOT);
            if (lower.startsWith(normalizedPrefix)) {
                prefixMatches.add(bucket);
            } else if (lower.contains(normalizedPrefix)) {
                containsMatches.add(bucket);
            }
        }

        Comparator<QueryStatsBucket> rankOrder = Comparator
                .comparingLong((QueryStatsBucket b) -> b.count.get())
                .thenComparing(b -> b.lastSeenAt)
                .reversed();

        prefixMatches.sort(rankOrder);
        containsMatches.sort(rankOrder);

        List<DistributedSearchContracts.SuggestItem> items = new ArrayList<>(boundedLimit);
        for (QueryStatsBucket match : prefixMatches) {
            if (items.size() >= boundedLimit) {
                break;
            }
            items.add(new DistributedSearchContracts.SuggestItem(match.query, "prefix_history", match.count.get()));
        }
        for (QueryStatsBucket match : containsMatches) {
            if (items.size() >= boundedLimit) {
                break;
            }
            items.add(new DistributedSearchContracts.SuggestItem(match.query, "query_history", match.count.get()));
        }

        long tookMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        return new DistributedSearchContracts.SuggestResponse(prefix.trim(), items, tookMillis);
    }

    public DistributedSearchContracts.QueryAnalyticsResponse snapshot() {
        long total = totalQueries.get();
        long zeros = zeroResultQueries.get();
        double zeroRate = total == 0L ? 0.0 : (double) zeros / total;

        long[] sortedLatencies;
        List<DistributedSearchContracts.RecentQueryStat> recentSnapshot;
        synchronized (this) {
            sortedLatencies = Arrays.copyOf(latencyRing, latencyCount);
            recentSnapshot = new ArrayList<>(recentQueries);
        }
        Arrays.sort(sortedLatencies);

        DistributedSearchContracts.QueryLatencyStats latencyStats = computeLatencyStats(sortedLatencies);

        Map<String, Long> profiles = new LinkedHashMap<>();
        profileCounts.entrySet().stream()
                .sorted(Map.Entry.<String, AtomicLong>comparingByValue(Comparator.comparingLong(AtomicLong::get)).reversed())
                .forEach(entry -> profiles.put(entry.getKey(), entry.getValue().get()));

        List<DistributedSearchContracts.ZeroResultQueryStat> topZero = zeroQueryBuckets.values().stream()
                .sorted(Comparator
                        .comparingLong((QueryStatsBucket b) -> b.count.get())
                        .thenComparing(b -> b.lastSeenAt)
                        .reversed())
                .limit(20)
                .map(b -> new DistributedSearchContracts.ZeroResultQueryStat(
                        b.query,
                        b.count.get(),
                        b.lastSeenAt,
                        b.lastProfile
                ))
                .toList();

        return new DistributedSearchContracts.QueryAnalyticsResponse(
                total,
                zeros,
                zeroRate,
                latencyStats,
                profiles,
                topZero,
                recentSnapshot,
                clock.instant()
        );
    }

    private static DistributedSearchContracts.QueryLatencyStats computeLatencyStats(long[] sorted) {
        if (sorted.length == 0) {
            return new DistributedSearchContracts.QueryLatencyStats(0.0, 0.0, 0.0, 0.0, 0.0, 0L);
        }
        long sum = 0L;
        for (long v : sorted) {
            sum += v;
        }
        return new DistributedSearchContracts.QueryLatencyStats(
                percentile(sorted, 0.50),
                percentile(sorted, 0.95),
                percentile(sorted, 0.99),
                (double) sum / sorted.length,
                (double) sorted[sorted.length - 1],
                sorted.length
        );
    }

    private static double percentile(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0.0;
        }
        int index = (int) Math.ceil(p * sorted.length) - 1;
        int clamped = Math.max(0, Math.min(sorted.length - 1, index));
        return sorted[clamped];
    }

    private static void recordBucket(
            ConcurrentHashMap<String, QueryStatsBucket> map,
            String query,
            String profile,
            Instant now
    ) {
        String key = query.toLowerCase(Locale.ROOT);
        if (!map.containsKey(key) && map.size() >= MAX_TRACKED_DISTINCT_QUERIES) {
            return;
        }
        QueryStatsBucket bucket = map.computeIfAbsent(key, ignored -> new QueryStatsBucket(query, profile, now));
        bucket.count.incrementAndGet();
        bucket.lastSeenAt = now;
        bucket.lastProfile = profile;
    }

    private static final class QueryStatsBucket {
        private final String query;
        private final AtomicLong count = new AtomicLong();
        private volatile Instant lastSeenAt;
        private volatile String lastProfile;

        private QueryStatsBucket(String query, String lastProfile, Instant lastSeenAt) {
            this.query = query;
            this.lastProfile = lastProfile;
            this.lastSeenAt = lastSeenAt;
        }
    }
}
