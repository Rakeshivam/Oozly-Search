package com.oozly.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Immutable input document indexed into Oozly Search with multi-field text, freshness, and link graph metadata.
 */
public record SearchDocument(
        String docId,
        String title,
        String headings,
        String body,
        Instant publishedAt,
        List<String> outgoingLinks,
        int inboundLinkCount
) {

    public SearchDocument {
        Objects.requireNonNull(docId, "docId must not be null");
        if (docId.isBlank()) {
            throw new IllegalArgumentException("docId must not be blank");
        }
        title = title == null ? "" : title;
        headings = headings == null ? "" : headings;
        body = body == null ? "" : body;
        outgoingLinks = outgoingLinks == null ? List.of() : List.copyOf(outgoingLinks);
        if (inboundLinkCount < 0) {
            throw new IllegalArgumentException("inboundLinkCount must be >= 0");
        }
    }

    public SearchDocument(String docId, String title, String body) {
        this(docId, title, "", body, null, List.of(), 0);
    }

    public SearchDocument(String docId, String title, String headings, String body) {
        this(docId, title, headings, body, null, List.of(), 0);
    }

    public String fieldText(IndexField field) {
        return switch (field) {
            case TITLE -> title;
            case HEADINGS -> headings;
            case BODY -> body;
        };
    }
}
