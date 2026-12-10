package com.oozly.core.index;

/**
 * Forward-only cursor iterating sorted internal document IDs, term frequencies, and positions.
 */
public interface PostingsCursor {

    int NO_MORE_DOCS = Integer.MAX_VALUE;

    /**
     * Current internal document ID, or -1 before the first advance, or NO_MORE_DOCS when exhausted.
     */
    int docId();

    /**
     * Term frequency in the current document.
     */
    int termFreq();

    /**
     * Position at ordinal index (0 <= index < termFreq()) within the current document.
     */
    int positionAt(int index);

    /**
     * Returns a defensive copy of all token positions in the current document.
     */
    default int[] copyPositions() {
        int tf = termFreq();
        int[] copy = new int[tf];
        for (int i = 0; i < tf; i++) {
            copy[i] = positionAt(i);
        }
        return copy;
    }

    /**
     * Advances to the next document in O(1) amortized time.
     */
    int nextDoc();

    /**
     * Advances to the first document >= targetDocId in O(log(gap)) time via exponential/binary search.
     */
    int advance(int targetDocId);

    /**
     * Total number of postings entries in the underlying list.
     */
    int docFreq();
}
