package com.oozly.query.service;

import com.oozly.query.QueryCoordinatorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.InetAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronously feeds newly discovered external URLs into Oozly Crawler Coordinator
 * with a bounded cooldown cache so live web results automatically populate local shards.
 */
@Service
public class AutoSeedClient {

    private static final Logger log = LoggerFactory.getLogger(AutoSeedClient.class);
    private static final Duration SEED_COOLDOWN = Duration.ofHours(1);
    private static final int MAX_CACHE_ENTRIES = 4096;

    private final QueryCoordinatorProperties properties;
    private final RestClient restClient;
    private final Clock clock;
    private final ConcurrentHashMap<String, Instant> recentlySeeded = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public AutoSeedClient(QueryCoordinatorProperties properties, RestClient restClient, Clock clock) {
        this.properties = properties;
        this.restClient = restClient;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * Filters and queues eligible public URLs asynchronously for crawling.
     *
     * @return number of URLs newly accepted for asynchronous seeding
     */
    public int enqueueAsync(List<String> candidateUrls) {
        if (!properties.autoSeedDiscoveredUrls() || candidateUrls == null || candidateUrls.isEmpty()) {
            return 0;
        }
        String baseUrl = properties.crawlerCoordinatorBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return 0;
        }

        Instant now = clock.instant();
        pruneExpiredIfNeeded(now);

        List<String> toSeed = new ArrayList<>();
        for (String rawUrl : candidateUrls) {
            String clean = cleanPublicHttpUrl(rawUrl);
            if (clean == null) {
                continue;
            }
            Instant prev = recentlySeeded.get(clean);
            if (prev != null && prev.plus(SEED_COOLDOWN).isAfter(now)) {
                continue;
            }
            recentlySeeded.put(clean, now);
            toSeed.add(clean);
            if (toSeed.size() >= Math.max(1, properties.maxLiveResults())) {
                break;
            }
        }
        if (toSeed.isEmpty()) {
            return 0;
        }

        String endpoint = baseUrl.replaceAll("/+$", "") + "/api/v1/seeds";
        int priority = properties.autoSeedPriority();
        executor.submit(() -> {
            try {
                restClient.post()
                        .uri(endpoint)
                        .body(new SeedIngestBody(toSeed, priority))
                        .retrieve()
                        .toBodilessEntity();
            } catch (Exception ex) {
                log.debug("Auto-seed dispatch skipped ({}): {}", endpoint, ex.getMessage());
            }
        });
        return toSeed.size();
    }

    private void pruneExpiredIfNeeded(Instant now) {
        if (recentlySeeded.size() < MAX_CACHE_ENTRIES) {
            return;
        }
        Instant cutoff = now.minus(SEED_COOLDOWN);
        recentlySeeded.entrySet().removeIf(entry -> entry.getValue().isBefore(cutoff));
        if (recentlySeeded.size() >= MAX_CACHE_ENTRIES) {
            recentlySeeded.clear();
        }
    }

    public static String cleanPublicHttpUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            String withoutFrag = rawUrl.trim().split("#", 2)[0];
            URI uri = URI.create(withoutFrag);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return null;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank() || isBlockedHostOrIp(host)) {
                return null;
            }
            return uri.toASCIIString();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean isBlockedHostOrIp(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lower)
                || lower.endsWith(".localhost")
                || lower.endsWith(".local")
                || lower.endsWith(".internal")
                || "127.0.0.1".equals(lower)
                || "0.0.0.0".equals(lower)
                || "::1".equals(lower)
                || "169.254.169.254".equals(lower)) {
            return true;
        }
        // Reject raw IPv4/IPv6 private/link-local literals without performing DNS I/O on query path.
        if (lower.matches("\\d+\\.\\d+\\.\\d+\\.\\d+") || lower.contains(":")) {
            try {
                InetAddress addr = InetAddress.getByName(lower);
                return addr.isAnyLocalAddress()
                        || addr.isLoopbackAddress()
                        || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress()
                        || addr.isMulticastAddress();
            } catch (Exception ignored) {
                return true;
            }
        }
        return false;
    }

    private record SeedIngestBody(List<String> urls, int priority) {
    }
}
