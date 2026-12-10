package com.oozly.core.index;

import java.util.Arrays;

/**
 * Compact primitive-array postings list storing sorted internal doc IDs, term frequencies,
 * and flat token positions with zero object boxing.
 *
 * <p>Space complexity: ~12 bytes per (doc, term) posting + 4 bytes per positional occurrence.
 * Seek complexity: O(log(gap)) via galloping + binary search on sorted docIds.
 */
public final class PostingsList {

    private static final int INITIAL_DOC_CAPACITY = 4;
    private static final int INITIAL_POS_CAPACITY = 8;

    private int[] docIds = new int[INITIAL_DOC_CAPACITY];
    private int[] termFreqs = new int[INITIAL_DOC_CAPACITY];
    private int[] posOffsets = new int[INITIAL_DOC_CAPACITY];
    private int docCount = 0;

    private int[] positions = new int[INITIAL_POS_CAPACITY];
    private int positionCount = 0;

    public void append(int internalDocId, int[] docPositions, int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("Posting must have positive term frequency");
        }
        if (docCount > 0 && internalDocId <= docIds[docCount - 1]) {
            throw new IllegalArgumentException(
                    "Doc IDs must be strictly ascending: prev=" + docIds[docCount - 1] + ", new=" + internalDocId);
        }

        ensureDocCapacity(docCount + 1);
        ensurePositionCapacity(positionCount + length);

        docIds[docCount] = internalDocId;
        termFreqs[docCount] = length;
        posOffsets[docCount] = positionCount;
        docCount++;

        System.arraycopy(docPositions, 0, positions, positionCount, length);
        positionCount += length;
    }

    public int docFreq() {
        return docCount;
    }

    public long totalTermFreq() {
        return positionCount;
    }

    public void trimToSize() {
        if (docIds.length != docCount) {
            docIds = Arrays.copyOf(docIds, docCount);
            termFreqs = Arrays.copyOf(termFreqs, docCount);
            posOffsets = Arrays.copyOf(posOffsets, docCount);
        }
        if (positions.length != positionCount) {
            positions = Arrays.copyOf(positions, positionCount);
        }
    }

    public PostingsCursor cursor() {
        return new ArrayPostingsCursor(docIds, termFreqs, posOffsets, positions, docCount);
    }

    private void ensureDocCapacity(int required) {
        if (required <= docIds.length) {
            return;
        }
        int newCap = Math.max(required, docIds.length + (docIds.length >> 1) + 2);
        docIds = Arrays.copyOf(docIds, newCap);
        termFreqs = Arrays.copyOf(termFreqs, newCap);
        posOffsets = Arrays.copyOf(posOffsets, newCap);
    }

    private void ensurePositionCapacity(int required) {
        if (required <= positions.length) {
            return;
        }
        int newCap = Math.max(required, positions.length + (positions.length >> 1) + 4);
        positions = Arrays.copyOf(positions, newCap);
    }

    private static final class ArrayPostingsCursor implements PostingsCursor {

        private final int[] docIds;
        private final int[] termFreqs;
        private final int[] posOffsets;
        private final int[] positions;
        private final int size;

        private int index = -1;
        private int currentDoc = -1;

        private ArrayPostingsCursor(
                int[] docIds,
                int[] termFreqs,
                int[] posOffsets,
                int[] positions,
                int size
        ) {
            this.docIds = docIds;
            this.termFreqs = termFreqs;
            this.posOffsets = posOffsets;
            this.positions = positions;
            this.size = size;
        }

        @Override
        public int docId() {
            return currentDoc;
        }

        @Override
        public int termFreq() {
            if (index < 0 || index >= size) {
                throw new IllegalStateException("Cursor is not positioned on a valid document");
            }
            return termFreqs[index];
        }

        @Override
        public int positionAt(int posIndex) {
            if (index < 0 || index >= size) {
                throw new IllegalStateException("Cursor is not positioned on a valid document");
            }
            int tf = termFreqs[index];
            if (posIndex < 0 || posIndex >= tf) {
                throw new IndexOutOfBoundsException("posIndex=" + posIndex + ", tf=" + tf);
            }
            return positions[posOffsets[index] + posIndex];
        }

        @Override
        public int nextDoc() {
            int nextIdx = index + 1;
            if (nextIdx >= size) {
                index = size;
                currentDoc = NO_MORE_DOCS;
                return NO_MORE_DOCS;
            }
            index = nextIdx;
            currentDoc = docIds[index];
            return currentDoc;
        }

        @Override
        public int advance(int targetDocId) {
            if (currentDoc == NO_MORE_DOCS) {
                return NO_MORE_DOCS;
            }
            if (index >= 0 && currentDoc >= targetDocId) {
                return currentDoc;
            }
            int start = Math.max(0, index + 1);
            if (start >= size) {
                index = size;
                currentDoc = NO_MORE_DOCS;
                return NO_MORE_DOCS;
            }
            if (docIds[start] >= targetDocId) {
                index = start;
                currentDoc = docIds[index];
                return currentDoc;
            }

            // Galloping search to bracket targetDocId in O(log(gap)) time.
            int low = start;
            int step = 1;
            int high = start + step;
            while (high < size && docIds[high] < targetDocId) {
                low = high;
                step <<= 1;
                high = start + step;
            }
            if (high >= size) {
                high = size - 1;
            }

            int pos = Arrays.binarySearch(docIds, low, high + 1, targetDocId);
            int foundIdx = pos >= 0 ? pos : -pos - 1;
            if (foundIdx >= size) {
                index = size;
                currentDoc = NO_MORE_DOCS;
                return NO_MORE_DOCS;
            }
            index = foundIdx;
            currentDoc = docIds[index];
            return currentDoc;
        }

        @Override
        public int docFreq() {
            return size;
        }
    }
}
