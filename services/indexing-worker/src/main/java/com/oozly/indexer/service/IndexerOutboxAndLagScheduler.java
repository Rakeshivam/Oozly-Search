package com.oozly.indexer.service;

import com.oozly.infra.jdbc.OutboxInboxJdbcHelper;
import com.oozly.infra.kafka.KafkaConsumerLagMonitor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
public class IndexerOutboxAndLagScheduler {

    private static final Logger log = LoggerFactory.getLogger(IndexerOutboxAndLagScheduler.class);

    private final OutboxInboxJdbcHelper outbox;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final KafkaConsumerLagMonitor lagMonitor;
    private final Clock clock;

    public IndexerOutboxAndLagScheduler(
            OutboxInboxJdbcHelper outbox,
            KafkaTemplate<String, String> kafkaTemplate,
            KafkaConsumerLagMonitor lagMonitor,
            Clock clock
    ) {
        this.outbox = outbox;
        this.kafkaTemplate = kafkaTemplate;
        this.lagMonitor = lagMonitor;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${oozly.indexer.outbox-interval:500ms}")
    public int publishPending() {
        List<OutboxInboxJdbcHelper.OutboxRow> rows = outbox.claimUnpublished(50);
        int count = 0;
        for (OutboxInboxJdbcHelper.OutboxRow row : rows) {
            try {
                kafkaTemplate.send(row.topic(), row.partitionKey(), row.payloadJson()).get(5, TimeUnit.SECONDS);
                outbox.markPublished(row.id(), clock.instant());
                count++;
            } catch (Exception ex) {
                log.warn("Failed relaying indexer outbox event {}: {}", row.id(), ex.getMessage());
                break;
            }
        }
        return count;
    }

    @Scheduled(fixedDelayString = "${oozly.indexer.lag-poll-interval:10s}")
    public void pollConsumerLag() {
        lagMonitor.refreshLagMetrics();
    }
}
