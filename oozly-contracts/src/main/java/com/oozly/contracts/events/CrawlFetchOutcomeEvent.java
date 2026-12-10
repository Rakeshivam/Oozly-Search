package com.oozly.contracts.events;

import java.time.Instant;

/**
 * Lifecycle outcome reported back to crawler-coordinator for frontier state transitions.
 */
public record CrawlFetchOutcomeEvent(
        String eventId,
        String urlHash,
        String canonicalUrl,
        String domain,
        String leaseToken,
        OutcomeStatus status,
        int httpStatus,
        String etag,
        String lastModified,
        String contentSha256,
        Instant nextRetryAt,
        String failureReason,
        Instant occurredAt,
        String traceId
) {

    public enum OutcomeStatus {
        FETCHED,
        NOT_MODIFIED,
        DEFERRED,
        BLOCKED,
        FAILED
    }
}
