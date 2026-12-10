package com.oozly.core.model;

import java.time.Instant;

/**
 * Lightweight stored metadata retained per internal document ID for result rendering and signal scoring.
 */
public record StoredDocumentInfo(
        int internalDocId,
        String externalDocId,
        String title,
        String snippet,
        Instant publishedAt,
        int inboundLinkCount
) {

    public StoredDocumentInfo(int internalDocId, String externalDocId, String title, String snippet) {
        this(internalDocId, externalDocId, title, snippet, null, 0);
    }
}
