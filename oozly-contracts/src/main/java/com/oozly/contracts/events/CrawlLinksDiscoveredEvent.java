package com.oozly.contracts.events;

import java.time.Instant;
import java.util.List;

/**
 * Outgoing links discovered on a fetched page to be considered by crawler-coordinator.
 */
public record CrawlLinksDiscoveredEvent(
        String eventId,
        String sourceUrlHash,
        String sourceCanonicalUrl,
        int sourceDepth,
        List<DiscoveredLink> links,
        Instant discoveredAt,
        String traceId
) {

    public CrawlLinksDiscoveredEvent {
        links = links == null ? List.of() : List.copyOf(links);
    }

    public record DiscoveredLink(
            String targetCanonicalUrl,
            String targetUrlHash,
            String anchorText,
            String rel
    ) {
    }
}
