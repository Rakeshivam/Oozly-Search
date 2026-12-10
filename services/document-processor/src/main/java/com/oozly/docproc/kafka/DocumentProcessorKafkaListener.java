package com.oozly.docproc.kafka;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.events.PageFetchedEvent;
import com.oozly.docproc.service.DocumentProcessingService;
import com.oozly.infra.kafka.KafkaConsumerLagMonitor;
import com.oozly.infra.kafka.KafkaRetryRouter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DocumentProcessorKafkaListener {

    private static final TypeReference<EventEnvelope<PageFetchedEvent>> PAGE_FETCHED_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final DocumentProcessingService processingService;
    private final KafkaRetryRouter retryRouter;
    private final KafkaConsumerLagMonitor lagMonitor;

    public DocumentProcessorKafkaListener(
            ObjectMapper objectMapper,
            DocumentProcessingService processingService,
            KafkaRetryRouter retryRouter,
            KafkaConsumerLagMonitor lagMonitor
    ) {
        this.objectMapper = objectMapper;
        this.processingService = processingService;
        this.retryRouter = retryRouter;
        this.lagMonitor = lagMonitor;
    }

    @KafkaListener(topics = KafkaTopics.DOC_PAGE_FETCHED, groupId = "document-processor-cg")
    public void onPageFetched(ConsumerRecord<String, String> record, Acknowledgment ack) {
        processRecord(record, ack);
    }

    @KafkaListener(topics = {"doc.page.fetched.retry.1", "doc.page.fetched.retry.2"}, groupId = "document-processor-retry-cg")
    public void onPageFetchedRetry(ConsumerRecord<String, String> record, Acknowledgment ack) {
        retryRouter.awaitRetryBackoffIfDue(record);
        processRecord(record, ack);
    }

    private void processRecord(ConsumerRecord<String, String> record, Acknowledgment ack) {
        try {
            EventEnvelope<PageFetchedEvent> envelope = objectMapper.readValue(record.value(), PAGE_FETCHED_TYPE);
            processingService.process(envelope.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            retryRouter.handleFailure(record, KafkaTopics.DOC_PAGE_FETCHED, ex);
            ack.acknowledge();
        }
    }

    @Scheduled(fixedDelayString = "10s")
    public void refreshConsumerLag() {
        lagMonitor.refreshLagMetrics();
    }
}
