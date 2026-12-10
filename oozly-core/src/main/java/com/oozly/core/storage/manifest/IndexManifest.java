package com.oozly.core.storage.manifest;

import java.util.List;

/**
 * Immutable committed snapshot of active index segments, tombstone files, and WAL checkpoint.
 */
public record IndexManifest(
        int formatVersion,
        long generation,
        long lastCommittedWalSeqNo,
        List<SegmentEntry> segments
) {

    public IndexManifest {
        segments = segments == null ? List.of() : List.copyOf(segments);
    }

    public record SegmentEntry(
            String segmentId,
            int docCount,
            String deleteFileName,
            long deleteGeneration
    ) {
        public boolean hasDeletes() {
            return deleteFileName != null && !deleteFileName.isBlank();
        }
    }
}
