package com.oozly.core.index;

import com.oozly.core.model.IndexField;
import com.oozly.core.model.StoredDocumentInfo;

import java.io.IOException;
import java.util.Optional;

/**
 * Uniform read-only segment abstraction shared by both InMemorySearchIndex and persistent disk segments.
 */
public interface SearchableSegment {

    int liveDocCount();

    int maxDocIdExclusive();

    boolean isLive(int localDocId);

    long fieldTokenSum(IndexField field);

    int docLength(IndexField field, int localDocId);

    int docFreq(IndexField field, String analyzedTerm);

    Optional<PostingsCursor> liveCursor(IndexField field, String analyzedTerm) throws IOException;

    StoredDocumentInfo storedDocument(int localDocId) throws IOException;
}
