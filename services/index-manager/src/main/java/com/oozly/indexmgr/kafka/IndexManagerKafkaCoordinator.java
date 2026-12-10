package com.oozly.indexmgr.kafka;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.events.SegmentBuiltEvent;
import com.oozly.indexmgr.service.ManifestCoordinatorService;
import com.oozly.infra.jdbc.OutboxInboxJdbcHelper;
import com.oozly.infra.kafka.KafkaConsumerLagMonitor;
import com.oozly.infra.kafka.KafkaRetryRouter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
public class IndexManagerKafkaCoordinator {

    private static final Logger log = LoggerFactory.getLogger(IndexManagerKafkaCoordinator.class);
    private static final TypeReference<EventEnvelope<SegmentBuiltEvent>> SEGMENT_BUILT_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final ManifestCoordinatorService manifestService;
    private final OutboxInboxJdbcHelper outbox;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final KafkaRetryRouter retryRouter;
    private final KafkaConsumerLagMonitor lagMonitor;
    private final Clock clock;

    public IndexManagerKafkaCoordinator(
            ObjectMapper objectMapper,
            ManifestCoordinatorService manifestService,
            OutboxInboxJdbcHelper outbox,
            KafkaTemplate<String, String> kafkaTemplate,
            KafkaRetryRouter retryRouter,
            KafkaConsumerLagMonitor lagMonitor,
            Clock clock
    ) {
        this.objectMapper = objectMapper;
        this.manifestService = manifestService;
        this.outbox = outbox;
        this.kafkaTemplate = kafkaTemplate;
        this.retryRouter = retryRouter;
        this.lagMonitor = lagMonitor;
        this.clock = clock;
    }

    @KafkaListener(topics = KafkaTopics.INDEX_SEGMENT_BUILT, groupId = "index-manager-cg")
    public void onSegmentBuilt(ConsumerRecord<String, String> record, Acknowledgment ack) {
        processSegmentBuilt(record, ack);
    }

    @KafkaListener(topics = {"index.segment.built.retry.1", "index.segment.built.retry.2"}, groupId = "index-manager-retry-cg")
    public void onSegmentBuiltRetry(ConsumerRecord<String, String> record, Acknowledgment ack) {
        retryRouter.awaitRetryBackoffIfDue(record);
        processSegmentBuilt(record, ack);
    }

    private void processSegmentBuilt(ConsumerRecord<String, String> record, Acknowledgment ack) {
        try {
            EventEnvelope<SegmentBuiltEvent> env = objectMapper.readValue(record.value(), SEGMENT_BUILT_TYPE);
            manifestService.publishBuiltSegment(env.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            retryRouter.handleFailure(record, KafkaTopics.INDEX_SEGMENT_BUILT, ex);
            ack.acknowledge();
        }
    }

    @Scheduled(fixedDelayString = "${oozly.indexmgr.outbox-interval:500ms}")
    public int publishOutbox() {
        List<OutboxInboxJdbcHelper.OutboxRow> rows = outbox.claimUnpublished(50);
        int count = 0;
        for (OutboxInboxJdbcHelper.OutboxRow row : rows) {
            try {
                kafkaTemplate.send(row.topic(), row.partitionKey(), row.payloadJson()).get(5, TimeUnit.SECONDS);
                outbox.markPublished(row.id(), clock.instant());
                count++;
            } catch (Exception ex) {
                log.warn("Failed relaying indexmgr outbox {}: {}", row.id(), ex.getMessage());
                break;
            }
        }
        return count;
    }

    @Scheduled(fixedDelayString = "${oozly.indexmgr.lag-poll-interval:10s}")
    public void pollLag() {
        lagMonitor.refreshLagMetrics();
    }
}
