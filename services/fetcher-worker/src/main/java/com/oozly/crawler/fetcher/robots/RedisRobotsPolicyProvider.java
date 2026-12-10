package com.oozly.crawler.fetcher.robots;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.crawler.core.fetch.HttpTransport;
import com.oozly.crawler.core.fetch.HttpTransportRequest;
import com.oozly.crawler.core.fetch.HttpTransportResponse;
import com.oozly.crawler.core.fetch.RobotsPolicyProvider;
import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.robots.RobotsPolicy;
import com.oozly.crawler.core.robots.RobotsTxtParser;
import com.oozly.crawler.core.security.PinningDnsResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves and caches host robots.txt policies in Redis with expiry and an in-memory fallback.
 */
@Component
public class RedisRobotsPolicyProvider implements RobotsPolicyProvider {

    private static final Logger log = LoggerFactory.getLogger(RedisRobotsPolicyProvider.class);
    private static final long MAX_ROBOTS_BYTES = 512 * 1024L;

    private final HttpTransport httpTransport;
    private final PinningDnsResolver pinningDnsResolver;
    private final CrawlScopePolicy scopePolicy;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;
    private final Map<String, CachedRobotsEntry> localCache = new ConcurrentHashMap<>();

    public RedisRobotsPolicyProvider(
            HttpTransport httpTransport,
            PinningDnsResolver pinningDnsResolver,
            CrawlScopePolicy scopePolicy,
            ObjectMapper objectMapper,
            @Autowired(required = false) StringRedisTemplate redisTemplate
    ) {
        this.httpTransport = httpTransport;
        this.pinningDnsResolver = pinningDnsResolver;
        this.scopePolicy = scopePolicy;
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Optional<RobotsPolicy> policyForHost(String scheme, String host, int port, Instant now) {
        String key = cacheKey(scheme, host, port);

        CachedRobotsEntry local = localCache.get(key);
        if (local != null && now.isBefore(local.expiresAt())) {
            return Optional.of(toPolicy(local));
        }

        Optional<CachedRobotsEntry> fromRedis = readFromRedis(key, now);
        if (fromRedis.isPresent()) {
            localCache.put(key, fromRedis.get());
            return Optional.of(toPolicy(fromRedis.get()));
        }

        Optional<CachedRobotsEntry> fetched = fetchRobots(scheme, host, port, now);
        if (fetched.isPresent()) {
            localCache.put(key, fetched.get());
            writeToRedis(key, fetched.get());
            return Optional.of(toPolicy(fetched.get()));
        }
        return Optional.empty();
    }

    private Optional<CachedRobotsEntry> fetchRobots(String scheme, String host, int port, Instant now) {
        String robotsUrl = buildRobotsUrl(scheme, host, port);
        try (PinningDnsResolver.Scope ignored = pinningDnsResolver.openScope()) {
            pinningDnsResolver.resolve(host);
            HttpTransportResponse response = httpTransport.execute(new HttpTransportRequest(
                    robotsUrl,
                    scopePolicy.userAgent(),
                    null,
                    null,
                    MAX_ROBOTS_BYTES
            ));

            int status = response.statusCode();
            Instant expiresAt = now.plus(scopePolicy.robotsCacheTtl());

            if (status >= 200 && status < 300) {
                String body = new String(response.bodyBytes(), StandardCharsets.UTF_8);
                return Optional.of(new CachedRobotsEntry(false, body, expiresAt));
            }
            if (status == 404 || status == 410) {
                return Optional.of(new CachedRobotsEntry(false, "", expiresAt));
            }
            if (status == 401 || status == 403) {
                return Optional.of(new CachedRobotsEntry(true, "", expiresAt));
            }
            // Fail closed on 5xx/429/unexpected redirects so robots rules are not bypassed.
            return Optional.empty();
        } catch (IOException ex) {
            log.warn("Failed to fetch robots.txt from {}: {}", robotsUrl, ex.getMessage());
            return Optional.empty();
        }
    }

    private RobotsPolicy toPolicy(CachedRobotsEntry entry) {
        if (entry.disallowAll()) {
            return RobotsPolicy.disallowAll(entry.expiresAt());
        }
        return RobotsTxtParser.parse(entry.rawRobotsTxt(), scopePolicy.userAgentProductToken(), entry.expiresAt());
    }

    private Optional<CachedRobotsEntry> readFromRedis(String key, Instant now) {
        if (redisTemplate == null) {
            return Optional.empty();
        }
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            CachedRobotsEntry entry = objectMapper.readValue(raw, CachedRobotsEntry.class);
            return now.isBefore(entry.expiresAt()) ? Optional.of(entry) : Optional.empty();
        } catch (Exception ex) {
            log.debug("Redis robots cache read fallback for {}: {}", key, ex.getMessage());
            return Optional.empty();
        }
    }

    private void writeToRedis(String key, CachedRobotsEntry entry) {
        if (redisTemplate == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(entry);
            redisTemplate.opsForValue().set(key, json, scopePolicy.robotsCacheTtl());
        } catch (Exception ex) {
            log.debug("Redis robots cache write ignored for {}: {}", key, ex.getMessage());
        }
    }

    private static String cacheKey(String scheme, String host, int port) {
        return "crawl:robots:" + scheme + ":" + host + ":" + port;
    }

    private static String buildRobotsUrl(String scheme, String host, int port) {
        boolean omitPort = (port <= 0)
                || ("http".equals(scheme) && port == 80)
                || ("https".equals(scheme) && port == 443);
        return omitPort ? scheme + "://" + host + "/robots.txt" : scheme + "://" + host + ":" + port + "/robots.txt";
    }

    public record CachedRobotsEntry(boolean disallowAll, String rawRobotsTxt, Instant expiresAt) {
    }
}
