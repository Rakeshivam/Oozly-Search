package com.oozly.docproc.service;

import com.oozly.docproc.persistence.DocumentMetadataRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
public class DocProcOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(DocProcOutboxRelay.class);

    private final DocumentMetadataRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final Clock clock;

    public DocProcOutboxRelay(
            DocumentMetadataRepository repository,
            KafkaTemplate<String, String> kafkaTemplate,
            Clock clock
    ) {
        this.repository = repository;
        this.kafkaTemplate = kafkaTemplate;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${oozly.docproc.outbox-interval:500ms}")
    public int publishPendingEvents() {
        List<DocumentMetadataRepository.OutboxRow> pending = repository.claimUnpublishedOutbox(50);
        int publishedCount = 0;
        for (DocumentMetadataRepository.OutboxRow row : pending) {
            try {
                kafkaTemplate.send(row.topic(), row.partitionKey(), row.payloadJson())
                        .get(5, TimeUnit.SECONDS);
                repository.markOutboxPublished(row.id(), clock.instant());
                publishedCount++;
            } catch (Exception ex) {
                log.warn("Failed to relay docproc outbox event {} to {}: {}", row.id(), row.topic(), ex.getMessage());
                break;
            }
        }
        return publishedCount;
    }
}
