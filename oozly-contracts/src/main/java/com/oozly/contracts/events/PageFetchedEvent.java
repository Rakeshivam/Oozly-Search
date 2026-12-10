package com.oozly.contracts.events;

import java.time.Instant;
import java.util.List;

/**
 * Structured output emitted by fetcher-worker after a permitted page is fetched.
 * Consumed by document-processor to extract fields, archive raw HTML, and emit DocumentProcessedEvent.
 */
public record PageFetchedEvent(
        String eventId,
        String docId,
        int shardId,
        String requestedUrl,
        String canonicalUrl,
        String finalUrl,
        List<String> redirectChain,
        int httpStatus,
        String contentType,
        String charset,
        String rawHtml,
        String rawHtmlSha256,
        long rawBytes,
        String etag,
        String lastModified,
        int depth,
        Instant fetchedAt,
        String traceId
) {

    public PageFetchedEvent {
        redirectChain = redirectChain == null ? List.of() : List.copyOf(redirectChain);
    }
}
