package com.oozly.docproc.core.model;

import com.oozly.contracts.events.DocumentProcessedEvent;

import java.time.Instant;
import java.util.List;

/**
 * Pure Java extraction output produced by DocumentExtractionPipeline prior to persistence and Kafka publication.
 */
public record ExtractedDocument(
        String pipelineVersion,
        String canonicalUrl,
        String finalUrl,
        String title,
        String metaDescription,
        List<DocumentProcessedEvent.HeadingSection> headings,
        String mainContent,
        String language,
        Instant publishedAt,
        List<DocumentProcessedEvent.OutgoingLink> outgoingLinks,
        DocumentProcessedEvent.StructuredMetadata structuredMetadata,
        String contentSha256,
        String rawHtmlSha256,
        long simHash64,
        int wordCount,
        boolean emptyDocument
) {

    public ExtractedDocument {
        headings = headings == null ? List.of() : List.copyOf(headings);
        outgoingLinks = outgoingLinks == null ? List.of() : List.copyOf(outgoingLinks);
    }
}
