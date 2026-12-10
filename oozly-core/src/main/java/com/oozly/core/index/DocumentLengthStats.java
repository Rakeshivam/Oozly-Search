package com.oozly.core.index;

import java.util.Arrays;

/**
 * Tracks primitive per-document token counts and field-level average document length in O(N) space
 * and O(1) lookup time.
 */
public final class DocumentLengthStats {

    private int[] lengths = new int[64];
    private int maxAllocatedDocId = -1;
    private int liveDocCount = 0;
    private long liveTotalTokens = 0L;

    public void record(int internalDocId, int tokenLength) {
        if (internalDocId < 0 || tokenLength < 0) {
            throw new IllegalArgumentException("Invalid docId or tokenLength");
        }
        if (internalDocId >= lengths.length) {
            int newCap = Math.max(internalDocId + 1, lengths.length + (lengths.length >> 1) + 16);
            lengths = Arrays.copyOf(lengths, newCap);
        }
        lengths[internalDocId] = tokenLength;
        if (internalDocId > maxAllocatedDocId) {
            maxAllocatedDocId = internalDocId;
        }
        liveDocCount++;
        liveTotalTokens += tokenLength;
    }

    public void tombstone(int internalDocId) {
        if (internalDocId < 0 || internalDocId > maxAllocatedDocId) {
            return;
        }
        if (liveDocCount > 0) {
            liveDocCount--;
            liveTotalTokens = Math.max(0L, liveTotalTokens - lengths[internalDocId]);
        }
    }

    public int lengthOf(int internalDocId) {
        if (internalDocId < 0 || internalDocId > maxAllocatedDocId) {
            return 0;
        }
        return lengths[internalDocId];
    }

    public int liveDocCount() {
        return liveDocCount;
    }

    public long liveTotalTokens() {
        return liveTotalTokens;
    }

    public double averageLength() {
        return liveDocCount == 0 ? 0.0 : (double) liveTotalTokens / liveDocCount;
    }
}
