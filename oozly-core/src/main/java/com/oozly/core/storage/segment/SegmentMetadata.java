package com.oozly.core.storage.segment;

import com.oozly.core.model.IndexField;
import com.oozly.core.storage.codec.ChecksumUtils;

import java.util.Map;

/**
 * Immutable segment header metadata and per-file integrity digests read from segment.meta.
 */
public record SegmentMetadata(
        int formatVersion,
        String segmentId,
        int docCount,
        long createdAtEpochMillis,
        Map<IndexField, Long> fieldTokenSums,
        Map<String, ChecksumUtils.FileDigest> fileDigests
) {

    public SegmentMetadata {
        fieldTokenSums = fieldTokenSums == null ? Map.of() : Map.copyOf(fieldTokenSums);
        fileDigests = fileDigests == null ? Map.of() : Map.copyOf(fileDigests);
    }
}
