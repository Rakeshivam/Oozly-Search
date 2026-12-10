package com.oozly.contracts.events;

import java.time.Instant;
import java.util.List;

/**
 * Published atomically by index-manager after promoting a new shard manifest generation.
 */
public record IndexGenerationPublishedEvent(
        String eventId,
        int shardId,
        long generation,
        String manifestMinioKey,
        List<String> activeSegmentIds,
        int totalLiveDocs,
        Instant publishedAt,
        String traceId
) {

    public IndexGenerationPublishedEvent {
        activeSegmentIds = activeSegmentIds == null ? List.of() : List.copyOf(activeSegmentIds);
    }
}
