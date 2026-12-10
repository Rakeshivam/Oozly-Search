package com.oozly.indexer.kafka;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.IndexReplayRequestEvent;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.indexer.service.ShardIndexingService;
import com.oozly.infra.kafka.KafkaRetryRouter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
public class IndexingKafkaListener {

    private static final TypeReference<EventEnvelope<DocumentProcessedEvent>> DOC_PROCESSED_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<EventEnvelope<IndexReplayRequestEvent>> REPLAY_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final ShardIndexingService indexingService;
    private final KafkaRetryRouter retryRouter;

    public IndexingKafkaListener(
            ObjectMapper objectMapper,
            ShardIndexingService indexingService,
            KafkaRetryRouter retryRouter
    ) {
        this.objectMapper = objectMapper;
        this.indexingService = indexingService;
        this.retryRouter = retryRouter;
    }

    @KafkaListener(topics = KafkaTopics.DOC_PROCESSED, groupId = "indexing-worker-cg")
    public void onDocumentProcessed(ConsumerRecord<String, String> record, Acknowledgment ack) {
        processWithRetry(record, ack);
    }

    @KafkaListener(topics = {"doc.processed.retry.1", "doc.processed.retry.2"}, groupId = "indexing-worker-retry-cg")
    public void onDocumentProcessedRetry(ConsumerRecord<String, String> record, Acknowledgment ack) {
        retryRouter.awaitRetryBackoffIfDue(record);
        processWithRetry(record, ack);
    }

    @KafkaListener(topics = KafkaTopics.INDEX_REPLAY_REQUESTED, groupId = "indexing-worker-replay-cg")
    public void onReplayRequested(ConsumerRecord<String, String> record, Acknowledgment ack) {
        try {
            EventEnvelope<IndexReplayRequestEvent> env = objectMapper.readValue(record.value(), REPLAY_TYPE);
            indexingService.handleReplayRequest(env.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            retryRouter.handleFailure(record, KafkaTopics.INDEX_REPLAY_REQUESTED, ex);
            ack.acknowledge();
        }
    }

    private void processWithRetry(ConsumerRecord<String, String> record, Acknowledgment ack) {
        try {
            EventEnvelope<DocumentProcessedEvent> env = objectMapper.readValue(record.value(), DOC_PROCESSED_TYPE);
            indexingService.processDocument(env.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            retryRouter.handleFailure(record, KafkaTopics.DOC_PROCESSED, ex);
            ack.acknowledge();
        }
    }
}
