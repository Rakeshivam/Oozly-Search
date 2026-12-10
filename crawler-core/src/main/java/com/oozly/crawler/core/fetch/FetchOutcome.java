package com.oozly.crawler.core.fetch;

import com.oozly.crawler.core.extract.HtmlLinkExtractor;

import java.time.Instant;
import java.util.List;

/**
 * Structured outcome produced by RedirectingFetchExecutor.
 */
public record FetchOutcome(
        Status status,
        String requestedUrl,
        String canonicalUrl,
        String finalUrl,
        List<String> redirectChain,
        int httpStatus,
        String contentType,
        String charset,
        String rawHtml,
        long rawBytes,
        String etag,
        String lastModified,
        Instant nextRetryAt,
        String failureReason,
        List<HtmlLinkExtractor.ExtractedAnchor> extractedLinks
) {

    public FetchOutcome {
        redirectChain = redirectChain == null ? List.of() : List.copyOf(redirectChain);
        extractedLinks = extractedLinks == null ? List.of() : List.copyOf(extractedLinks);
    }

    public enum Status {
        FETCHED,
        NOT_MODIFIED,
        DEFERRED,
        BLOCKED,
        FAILED
    }
}
