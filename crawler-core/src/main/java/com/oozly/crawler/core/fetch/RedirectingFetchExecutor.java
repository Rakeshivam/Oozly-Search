package com.oozly.crawler.core.fetch;

import com.oozly.crawler.core.extract.HtmlLinkExtractor;
import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.policy.RetryPolicy;
import com.oozly.crawler.core.robots.RobotsPolicy;
import com.oozly.crawler.core.security.PinningDnsResolver;
import com.oozly.crawler.core.security.SsrfAddressValidator;
import com.oozly.crawler.core.security.SsrfPolicyException;
import com.oozly.crawler.core.url.UrlNormalizer;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Executes an HTTP crawl fetch with hop-by-hop redirect validation, single-lookup DNS pinning,
 * SSRF checking, robots.txt compliance, conditional headers, and retry scheduling.
 */
public final class RedirectingFetchExecutor {

    private final HttpTransport transport;
    private final PinningDnsResolver pinningDnsResolver;
    private final SsrfAddressValidator ssrfValidator;
    private final RobotsPolicyProvider robotsProvider;
    private final CrawlScopePolicy scopePolicy;
    private final RetryPolicy retryPolicy;
    private final Clock clock;

    public RedirectingFetchExecutor(
            HttpTransport transport,
            PinningDnsResolver pinningDnsResolver,
            SsrfAddressValidator ssrfValidator,
            RobotsPolicyProvider robotsProvider,
            CrawlScopePolicy scopePolicy,
            RetryPolicy retryPolicy,
            Clock clock
    ) {
        this.transport = transport;
        this.pinningDnsResolver = pinningDnsResolver;
        this.ssrfValidator = ssrfValidator;
        this.robotsProvider = robotsProvider;
        this.scopePolicy = scopePolicy;
        this.retryPolicy = retryPolicy;
        this.clock = clock;
    }

    public FetchOutcome fetch(FetchRequest request) {
        Instant now = clock.instant();
        Optional<String> normalizedInitial = UrlNormalizer.normalize(request.url());
        if (normalizedInitial.isEmpty()) {
            return blocked(request.url(), request.url(), List.of(), 0, "Invalid or unsupported URL scheme");
        }
        if (request.depth() > scopePolicy.maxDepth()) {
            return blocked(request.url(), normalizedInitial.get(), List.of(), 0,
                    "Depth limit exceeded: " + request.depth() + " > " + scopePolicy.maxDepth());
        }

        String currentUrl = normalizedInitial.get();
        List<String> redirectChain = new ArrayList<>();
        Set<String> visitedInChain = new HashSet<>();
        visitedInChain.add(currentUrl);

        for (int hop = 0; hop <= scopePolicy.maxRedirects(); hop++) {
            URI currentUri = URI.create(currentUrl);
            String host = currentUri.getHost();

            if (!scopePolicy.isHostPermitted(host)) {
                return blocked(request.url(), currentUrl, redirectChain, 0,
                        "Host outside permitted crawl scope: " + host);
            }

            try (PinningDnsResolver.Scope ignored = pinningDnsResolver.openScope()) {
                try {
                    ssrfValidator.validateHostname(host);
                    // Single DNS lookup & IP validation pinned for both pre-check and HTTP transport connect.
                    pinningDnsResolver.resolve(host);
                } catch (SsrfPolicyException | IOException ex) {
                    return blocked(request.url(), currentUrl, redirectChain, 0,
                            "SSRF or DNS validation rejected hop: " + ex.getMessage());
                }

                int effectivePort = currentUri.getPort();
                Optional<RobotsPolicy> robotsOpt = robotsProvider.policyForHost(
                        currentUri.getScheme(), host, effectivePort, now);
                if (robotsOpt.isEmpty()) {
                    return deferOrFail(request, currentUrl, redirectChain, 503, null,
                            "robots.txt temporarily unavailable (fail-closed)", now);
                }
                if (!robotsOpt.get().isAllowed(currentUrl)) {
                    return blocked(request.url(), currentUrl, redirectChain, 0,
                            "Disallowed by robots.txt for " + scopePolicy.userAgentProductToken());
                }

                HttpTransportResponse response;
                try {
                    String ifNoneMatch = hop == 0 ? request.lastEtag() : null;
                    String ifModifiedSince = hop == 0 ? request.lastModified() : null;
                    response = transport.execute(new HttpTransportRequest(
                            currentUrl,
                            scopePolicy.userAgent(),
                            ifNoneMatch,
                            ifModifiedSince,
                            scopePolicy.maxResponseBytes()
                    ));
                } catch (HttpClient5Transport.PayloadTooLargeException
                         | HttpClient5Transport.UnsupportedContentTypeException ex) {
                    return blocked(request.url(), currentUrl, redirectChain, 0, ex.getMessage());
                } catch (IOException ex) {
                    return deferOrFail(request, currentUrl, redirectChain, 0, null,
                            "Transport error: " + ex.getMessage(), now);
                }

                int status = response.statusCode();
                if (status == 304) {
                    return new FetchOutcome(
                            FetchOutcome.Status.NOT_MODIFIED,
                            request.url(),
                            normalizedInitial.get(),
                            currentUrl,
                            redirectChain,
                            status,
                            response.contentType(),
                            response.charset(),
                            "",
                            0L,
                            response.headerIgnoreCase("ETag"),
                            response.headerIgnoreCase("Last-Modified"),
                            null,
                            null,
                            List.of()
                    );
                }

                if (isRedirect(status)) {
                    String location = response.headerIgnoreCase("Location");
                    if (location == null || location.isBlank()) {
                        return failed(request.url(), normalizedInitial.get(), currentUrl, redirectChain, status,
                                "Redirect status " + status + " missing Location header");
                    }
                    Optional<String> nextUrlOpt = UrlNormalizer.resolveAndNormalize(currentUrl, location);
                    if (nextUrlOpt.isEmpty()) {
                        return blocked(request.url(), currentUrl, redirectChain, status,
                                "Redirect target invalid or disallowed scheme: " + location);
                    }
                    String nextUrl = nextUrlOpt.get();
                    if (!visitedInChain.add(nextUrl)) {
                        return blocked(request.url(), nextUrl, redirectChain, status,
                                "Redirect loop detected at: " + nextUrl);
                    }
                    if (hop == scopePolicy.maxRedirects()) {
                        return failed(request.url(), normalizedInitial.get(), currentUrl, redirectChain, status,
                                "Max redirects exceeded (" + scopePolicy.maxRedirects() + ")");
                    }
                    redirectChain.add(currentUrl);
                    currentUrl = nextUrl;
                    continue;
                }

                if (status >= 200 && status < 300) {
                    Charset charset = safeCharset(response.charset());
                    String html = new String(response.bodyBytes(), charset);
                    List<HtmlLinkExtractor.ExtractedAnchor> links = HtmlLinkExtractor.extractLinks(html, currentUrl);
                    return new FetchOutcome(
                            FetchOutcome.Status.FETCHED,
                            request.url(),
                            normalizedInitial.get(),
                            currentUrl,
                            redirectChain,
                            status,
                            response.contentType(),
                            charset.name(),
                            html,
                            response.bodyBytes().length,
                            response.headerIgnoreCase("ETag"),
                            response.headerIgnoreCase("Last-Modified"),
                            null,
                            null,
                            links
                    );
                }

                if (retryPolicy.isRetryableHttpStatus(status)) {
                    return deferOrFail(request, currentUrl, redirectChain, status,
                            response.headerIgnoreCase("Retry-After"),
                            "Retryable HTTP status " + status, now);
                }

                return blocked(request.url(), currentUrl, redirectChain, status,
                        "Permanent HTTP status " + status);
            }
        }

        return failed(request.url(), normalizedInitial.get(), currentUrl, redirectChain, 0, "Max redirects exceeded");
    }

    private FetchOutcome deferOrFail(
            FetchRequest request,
            String finalUrl,
            List<String> redirectChain,
            int status,
            String retryAfter,
            String reason,
            Instant now
    ) {
        String canonical = UrlNormalizer.normalize(request.url()).orElse(request.url());
        if (retryPolicy.canRetry(request.retryCount())) {
            Instant nextRetryAt = retryPolicy.nextRetryAt(request.retryCount(), retryAfter, now);
            return new FetchOutcome(
                    FetchOutcome.Status.DEFERRED,
                    request.url(),
                    canonical,
                    finalUrl,
                    redirectChain,
                    status,
                    null,
                    null,
                    "",
                    0L,
                    null,
                    null,
                    nextRetryAt,
                    reason,
                    List.of()
            );
        }
        return failed(request.url(), canonical, finalUrl, redirectChain, status, reason + " (retries exhausted)");
    }

    private static FetchOutcome blocked(
            String requestedUrl,
            String finalUrl,
            List<String> redirectChain,
            int httpStatus,
            String reason
    ) {
        String canonical = UrlNormalizer.normalize(requestedUrl).orElse(requestedUrl);
        return new FetchOutcome(
                FetchOutcome.Status.BLOCKED,
                requestedUrl,
                canonical,
                finalUrl,
                redirectChain,
                httpStatus,
                null,
                null,
                "",
                0L,
                null,
                null,
                null,
                reason,
                List.of()
        );
    }

    private static FetchOutcome failed(
            String requestedUrl,
            String canonicalUrl,
            String finalUrl,
            List<String> redirectChain,
            int httpStatus,
            String reason
    ) {
        return new FetchOutcome(
                FetchOutcome.Status.FAILED,
                requestedUrl,
                canonicalUrl,
                finalUrl,
                redirectChain,
                httpStatus,
                null,
                null,
                "",
                0L,
                null,
                null,
                null,
                reason,
                List.of()
        );
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static Charset safeCharset(String charsetName) {
        if (charsetName == null || charsetName.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(charsetName);
        } catch (Exception ex) {
            return StandardCharsets.UTF_8;
        }
    }
}
