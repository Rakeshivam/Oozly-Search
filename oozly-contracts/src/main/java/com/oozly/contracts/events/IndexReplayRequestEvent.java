package com.oozly.contracts.events;

import java.time.Instant;

/**
 * Emitted by index-manager or operator endpoint to trigger deterministic replay/reconciliation.
 */
public record IndexReplayRequestEvent(
        String eventId,
        int shardId,
        long targetGeneration,
        String reason,
        Instant requestedAt,
        String traceId
) {
}
