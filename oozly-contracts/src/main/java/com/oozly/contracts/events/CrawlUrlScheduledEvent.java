package com.oozly.contracts.events;

import java.time.Instant;

/**
 * Scheduled crawl dispatch emitted by crawler-coordinator when a frontier lease is granted.
 */
public record CrawlUrlScheduledEvent(
        String urlHash,
        String canonicalUrl,
        String domain,
        int depth,
        int retryCount,
        String leaseToken,
        Instant leaseExpiresAt,
        String lastEtag,
        String lastModified,
        String traceId
) {
}
