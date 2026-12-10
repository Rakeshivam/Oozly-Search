package com.oozly.contracts.events;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Structured document representation emitted by document-processor after safe parsing,
 * boilerplate removal, Unicode normalization, and duplicate fingerprinting.
 */
public record DocumentProcessedEvent(
        String eventId,
        String pipelineVersion,
        String docId,
        int shardId,
        String canonicalUrl,
        String finalUrl,
        String title,
        String metaDescription,
        List<HeadingSection> headings,
        String mainContent,
        String language,
        Instant publishedAt,
        List<OutgoingLink> outgoingLinks,
        StructuredMetadata structuredMetadata,
        String contentSha256,
        String rawHtmlSha256,
        long simHash64,
        String nearDuplicateOfDocId,
        Integer nearDuplicateDistance,
        String rawObjectUri,
        boolean emptyDocument,
        Instant fetchedAt,
        Instant processedAt,
        String traceId
) {

    public DocumentProcessedEvent {
        headings = headings == null ? List.of() : List.copyOf(headings);
        outgoingLinks = outgoingLinks == null ? List.of() : List.copyOf(outgoingLinks);
        structuredMetadata = structuredMetadata == null
                ? new StructuredMetadata(Map.of(), Map.of(), List.of(), null, List.of())
                : structuredMetadata;
    }

    public record HeadingSection(int level, String text) {
    }

    public record OutgoingLink(String targetUrl, String anchorText, String rel) {
    }

    public record StructuredMetadata(
            Map<String, String> openGraph,
            Map<String, String> twitterCard,
            List<Map<String, Object>> jsonLdObjects,
            String author,
            List<String> keywords
    ) {

        public StructuredMetadata {
            openGraph = openGraph == null ? Map.of() : Map.copyOf(openGraph);
            twitterCard = twitterCard == null ? Map.of() : Map.copyOf(twitterCard);
            jsonLdObjects = jsonLdObjects == null ? List.of() : List.copyOf(jsonLdObjects);
            keywords = keywords == null ? List.of() : List.copyOf(keywords);
        }
    }
}
