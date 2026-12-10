package com.oozly.crawler.core.fetch;

import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.policy.RetryPolicy;
import com.oozly.crawler.core.robots.RobotsPolicy;
import com.oozly.crawler.core.security.DnsResolverPort;
import com.oozly.crawler.core.security.PinningDnsResolver;
import com.oozly.crawler.core.security.SsrfAddressValidator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RedirectingFetchExecutorTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final DnsResolverPort PUBLIC_DNS = host -> {
        if ("localhost".equals(host) || "internal.local".equals(host)) {
            return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{127, 0, 0, 1})};
        }
        return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
    };

    @Test
    void shouldFollowValidRedirectsAndExtractLinks() {
        HttpTransport transport = req -> {
            if ("https://example.com/old".equals(req.url())) {
                return new HttpTransportResponse(301, Map.of("Location", "/new"), null, "UTF-8", new byte[0]);
            }
            String html = "<html><head><title>New Page</title></head><body><a href='/docs'>Docs</a></body></html>";
            return new HttpTransportResponse(200, Map.of("ETag", "\"v2\""), "text/html", "UTF-8",
                    html.getBytes(StandardCharsets.UTF_8));
        };

        RedirectingFetchExecutor executor = executor(transport, (s, h, p, t) -> Optional.of(RobotsPolicy.allowAll(NOW.plusSeconds(3600))),
                CrawlScopePolicy.defaults());

        FetchOutcome outcome = executor.fetch(new FetchRequest("https://example.com/old", 0, 0, null, null));

        assertThat(outcome.status()).isEqualTo(FetchOutcome.Status.FETCHED);
        assertThat(outcome.finalUrl()).isEqualTo("https://example.com/new");
        assertThat(outcome.redirectChain()).containsExactly("https://example.com/old");
        assertThat(outcome.etag()).isEqualTo("\"v2\"");
        assertThat(outcome.extractedLinks()).extracting("canonicalUrl")
                .containsExactly("https://example.com/docs");
    }

    @Test
    void shouldBlockRedirectTargetingLocalhostOrMetadata() {
        HttpTransport transport = req -> new HttpTransportResponse(
                302, Map.of("Location", "http://169.254.169.254/latest/meta-data/"), null, "UTF-8", new byte[0]);

        RedirectingFetchExecutor executor = executor(transport, (s, h, p, t) -> Optional.of(RobotsPolicy.allowAll(NOW.plusSeconds(3600))),
                CrawlScopePolicy.defaults());

        FetchOutcome outcome = executor.fetch(new FetchRequest("https://example.com/start", 0, 0, null, null));

        assertThat(outcome.status()).isEqualTo(FetchOutcome.Status.BLOCKED);
        assertThat(outcome.failureReason()).contains("SSRF");
    }

    @Test
    void shouldDetectRedirectLoopsAndMaxHops() {
        HttpTransport loopTransport = req -> {
            if (req.url().endsWith("/a")) {
                return new HttpTransportResponse(302, Map.of("Location", "/b"), null, "UTF-8", new byte[0]);
            }
            return new HttpTransportResponse(302, Map.of("Location", "/a"), null, "UTF-8", new byte[0]);
        };

        RedirectingFetchExecutor executor = executor(loopTransport, (s, h, p, t) -> Optional.of(RobotsPolicy.allowAll(NOW.plusSeconds(3600))),
                CrawlScopePolicy.defaults());

        FetchOutcome outcome = executor.fetch(new FetchRequest("https://example.com/a", 0, 0, null, null));

        assertThat(outcome.status()).isEqualTo(FetchOutcome.Status.BLOCKED);
        assertThat(outcome.failureReason()).contains("loop");
    }

    @Test
    void shouldHandleConditional304NotModified() {
        HttpTransport transport = req -> {
            assertThat(req.ifNoneMatch()).isEqualTo("\"etag-1\"");
            assertThat(req.ifModifiedSince()).isEqualTo("Wed, 09 Dec 2026 10:00:00 GMT");
            return new HttpTransportResponse(304, Map.of("ETag", "\"etag-1\""), null, "UTF-8", new byte[0]);
        };

        RedirectingFetchExecutor executor = executor(transport, (s, h, p, t) -> Optional.of(RobotsPolicy.allowAll(NOW.plusSeconds(3600))),
                CrawlScopePolicy.defaults());

        FetchOutcome outcome = executor.fetch(new FetchRequest(
                "https://example.com/page", 0, 0, "\"etag-1\"", "Wed, 09 Dec 2026 10:00:00 GMT"));

        assertThat(outcome.status()).isEqualTo(FetchOutcome.Status.NOT_MODIFIED);
        assertThat(outcome.httpStatus()).isEqualTo(304);
    }

    @Test
    void shouldRespectRetryAfterSecondsAndFailAfterMaxRetries() {
        HttpTransport transport = req -> new HttpTransportResponse(
                503, Map.of("Retry-After", "120"), null, "UTF-8", new byte[0]);

        RedirectingFetchExecutor executor = executor(transport, (s, h, p, t) -> Optional.of(RobotsPolicy.allowAll(NOW.plusSeconds(3600))),
                CrawlScopePolicy.defaults());

        FetchOutcome deferred = executor.fetch(new FetchRequest("https://example.com/busy", 0, 0, null, null));
        assertThat(deferred.status()).isEqualTo(FetchOutcome.Status.DEFERRED);
        assertThat(deferred.nextRetryAt()).isEqualTo(NOW.plusSeconds(120));

        FetchOutcome exhausted = executor.fetch(new FetchRequest("https://example.com/busy", 0, 4, null, null));
        assertThat(exhausted.status()).isEqualTo(FetchOutcome.Status.FAILED);
    }

    @Test
    void shouldDeferWhenRobotsTemporarilyUnavailableAndBlockDisallowedDomain() {
        HttpTransport unusedTransport = req -> {
            throw new IOException("Should not be called");
        };

        RedirectingFetchExecutor robotsDown = executor(unusedTransport, (s, h, p, t) -> Optional.empty(),
                CrawlScopePolicy.defaults());
        assertThat(robotsDown.fetch(new FetchRequest("https://example.com/", 0, 0, null, null)).status())
                .isEqualTo(FetchOutcome.Status.DEFERRED);

        CrawlScopePolicy restricted = new CrawlScopePolicy(
                null, null, Set.of("allowed.org"), 2, 100, 3, 1024 * 1024,
                Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMillis(200), Duration.ofHours(1), false);
        RedirectingFetchExecutor scoped = executor(unusedTransport, (s, h, p, t) -> Optional.of(RobotsPolicy.allowAll(NOW.plusSeconds(3600))),
                restricted);
        assertThat(scoped.fetch(new FetchRequest("https://other.org/", 0, 0, null, null)).status())
                .isEqualTo(FetchOutcome.Status.BLOCKED);
    }

    private static RedirectingFetchExecutor executor(
            HttpTransport transport,
            RobotsPolicyProvider robotsProvider,
            CrawlScopePolicy policy
    ) {
        SsrfAddressValidator validator = new SsrfAddressValidator(policy.allowLoopbackForTest());
        PinningDnsResolver pinning = new PinningDnsResolver(PUBLIC_DNS, validator);
        return new RedirectingFetchExecutor(
                transport,
                pinning,
                validator,
                robotsProvider,
                policy,
                RetryPolicy.defaults(),
                FIXED_CLOCK
        );
    }
}
