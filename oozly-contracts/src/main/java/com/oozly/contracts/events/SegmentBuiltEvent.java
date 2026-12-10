package com.oozly.contracts.events;

import java.time.Instant;
import java.util.List;

/**
 * Published by indexing-worker after immutable segment files pass checksums and are uploaded to MinIO.
 */
public record SegmentBuiltEvent(
        String eventId,
        int shardId,
        String segmentId,
        int docCount,
        String minioSegmentPrefix,
        List<String> segmentFiles,
        long walSequenceNumber,
        Instant builtAt,
        String traceId
) {

    public SegmentBuiltEvent {
        segmentFiles = segmentFiles == null ? List.of() : List.copyOf(segmentFiles);
    }
}
