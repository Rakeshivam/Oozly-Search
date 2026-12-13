package com.oozly.query.service;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.query.QueryCoordinatorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Enriches Oozly shard search hits with canonical URLs, domains, and publication timestamps
 * resolved via document-processor metadata storage. Fails open if metadata lookup is unavailable.
 */
@Service
public class MetadataEnrichmentClient {

    private static final Logger log = LoggerFactory.getLogger(MetadataEnrichmentClient.class);

    private final QueryCoordinatorProperties properties;
    private final RestClient restClient;

    public MetadataEnrichmentClient(QueryCoordinatorProperties properties, RestClient restClient) {
        this.properties = properties;
        this.restClient = restClient;
    }

    public List<DistributedSearchContracts.CandidateHitDto> enrichHits(
            List<DistributedSearchContracts.CandidateHitDto> hits
    ) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        String baseUrl = properties.documentProcessorBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return hits;
        }

        List<String> docIdsToLookup = hits.stream()
                .filter(h -> h.shardId() >= 0 && (h.url() == null || h.url().isBlank()))
                .map(DistributedSearchContracts.CandidateHitDto::docId)
                .filter(Objects::nonNull)
                .distinct()
                .limit(200)
                .toList();
        if (docIdsToLookup.isEmpty()) {
            return hits;
        }

        Map<String, DistributedSearchContracts.DocumentMetadataItem> lookup = fetchMetadata(baseUrl, docIdsToLookup);
        if (lookup.isEmpty()) {
            return hits;
        }

        List<DistributedSearchContracts.CandidateHitDto> enriched = new ArrayList<>(hits.size());
        for (DistributedSearchContracts.CandidateHitDto hit : hits) {
            DistributedSearchContracts.DocumentMetadataItem meta = lookup.get(hit.docId());
            if (meta == null) {
                enriched.add(hit);
                continue;
            }
            String resolvedUrl = blankOr(hit.url(), meta.url());
            String resolvedDomain = blankOr(hit.domain(), blankOr(meta.domain(), extractHost(resolvedUrl)));
            Instant resolvedPublishedAt = hit.publishedAt() != null ? hit.publishedAt() : meta.publishedAt();
            String resolvedSnippet = (hit.snippet() == null || hit.snippet().isBlank()) && meta.metaDescription() != null
                    ? meta.metaDescription()
                    : hit.snippet();

            enriched.add(new DistributedSearchContracts.CandidateHitDto(
                    hit.shardId(),
                    hit.replicaId(),
                    hit.docId(),
                    hit.score(),
                    hit.title(),
                    resolvedSnippet,
                    hit.explanation(),
                    resolvedUrl,
                    resolvedDomain,
                    resolvedPublishedAt,
                    hit.source()
            ));
        }
        return enriched;
    }

    private Map<String, DistributedSearchContracts.DocumentMetadataItem> fetchMetadata(
            String baseUrl,
            List<String> docIds
    ) {
        try {
            DistributedSearchContracts.DocumentMetadataLookupResponse resp = restClient.post()
                    .uri(baseUrl.replaceAll("/+$", "") + "/internal/documents/metadata/lookup")
                    .body(new DistributedSearchContracts.DocumentMetadataLookupRequest(docIds))
                    .retrieve()
                    .body(DistributedSearchContracts.DocumentMetadataLookupResponse.class);
            return resp != null && resp.items() != null ? resp.items() : Map.of();
        } catch (Exception ex) {
            log.debug("Metadata enrichment skipped (document-processor unreachable): {}", ex.getMessage());
            return Map.of();
        }
    }

    private static String blankOr(String primary, String fallback) {
        return (primary != null && !primary.isBlank()) ? primary : fallback;
    }

    private static String extractHost(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(url).getHost();
            return host != null && !host.isBlank() ? host.toLowerCase(Locale.ROOT) : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
