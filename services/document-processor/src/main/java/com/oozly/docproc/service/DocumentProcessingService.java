package com.oozly.docproc.service;

import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.events.PageFetchedEvent;
import com.oozly.docproc.DocProcProperties;
import com.oozly.docproc.core.extract.DocumentExtractionPipeline;
import com.oozly.docproc.core.fingerprint.SimHashFingerprinter;
import com.oozly.docproc.core.model.ExtractedDocument;
import com.oozly.docproc.persistence.DocumentMetadataRepository;
import com.oozly.docproc.storage.RawHtmlObjectStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class DocumentProcessingService {

    public static final String CONSUMER_GROUP = "document-processor-cg";

    private final DocumentExtractionPipeline extractionPipeline;
    private final RawHtmlObjectStore rawHtmlObjectStore;
    private final DocumentMetadataRepository repository;
    private final DocProcProperties properties;
    private final Clock clock;

    public DocumentProcessingService(
            DocumentExtractionPipeline extractionPipeline,
            RawHtmlObjectStore rawHtmlObjectStore,
            DocumentMetadataRepository repository,
            DocProcProperties properties,
            Clock clock
    ) {
        this.extractionPipeline = extractionPipeline;
        this.rawHtmlObjectStore = rawHtmlObjectStore;
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public Optional<DocumentProcessedEvent> process(PageFetchedEvent fetchedEvent) {
        Instant now = clock.instant();
        if (!repository.markInboxProcessed(CONSUMER_GROUP, fetchedEvent.eventId(), now)) {
            return Optional.empty();
        }

        String fallbackUrl = (fetchedEvent.finalUrl() != null && !fetchedEvent.finalUrl().isBlank())
                ? fetchedEvent.finalUrl()
                : fetchedEvent.canonicalUrl();

        ExtractedDocument extracted = extractionPipeline.extract(
                fetchedEvent.rawHtml(),
                fallbackUrl,
                fetchedEvent.rawHtmlSha256()
        );

        if (repository.isAlreadyProcessedAtVersion(
                fetchedEvent.docId(), extracted.rawHtmlSha256(), extracted.pipelineVersion())) {
            return Optional.empty();
        }

        String rawObjectUri = rawHtmlObjectStore.storeRawHtml(
                fetchedEvent.shardId(),
                fetchedEvent.docId(),
                extracted.rawHtmlSha256(),
                extracted.canonicalUrl(),
                extracted.pipelineVersion(),
                fetchedEvent.rawHtml()
        );

        short[] bands = SimHashFingerprinter.splitIntoFourBands(extracted.simHash64());
        DocumentMetadataRepository.NearDuplicateMatch nearDup = null;
        if (!extracted.emptyDocument() && extracted.wordCount() >= SimHashFingerprinter.MIN_TOKENS_FOR_SIMHASH) {
            nearDup = repository.findClosestNearDuplicate(
                    fetchedEvent.docId(),
                    extracted.simHash64(),
                    bands,
                    properties.simhashHammingThreshold()
            ).orElse(null);
        }

        Instant fetchedAt = fetchedEvent.fetchedAt() != null ? fetchedEvent.fetchedAt() : now;
        DocumentProcessedEvent processedEvent = new DocumentProcessedEvent(
                UUID.randomUUID().toString(),
                extracted.pipelineVersion(),
                fetchedEvent.docId(),
                fetchedEvent.shardId(),
                extracted.canonicalUrl(),
                extracted.finalUrl(),
                extracted.title(),
                extracted.metaDescription(),
                extracted.headings(),
                extracted.mainContent(),
                extracted.language(),
                extracted.publishedAt(),
                extracted.outgoingLinks(),
                extracted.structuredMetadata(),
                extracted.contentSha256(),
                extracted.rawHtmlSha256(),
                extracted.simHash64(),
                nearDup != null ? nearDup.docId() : null,
                nearDup != null ? nearDup.distance() : null,
                rawObjectUri,
                extracted.emptyDocument(),
                fetchedAt,
                now,
                fetchedEvent.traceId()
        );

        repository.saveMetadataAndOutbox(
                fetchedEvent.docId(),
                fetchedEvent.shardId(),
                extracted,
                bands,
                nearDup,
                rawObjectUri,
                fetchedAt,
                now,
                processedEvent,
                fetchedEvent.traceId()
        );

        return Optional.of(processedEvent);
    }
}
