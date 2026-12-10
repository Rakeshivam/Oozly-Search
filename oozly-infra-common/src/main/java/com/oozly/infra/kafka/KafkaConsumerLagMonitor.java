package com.oozly.infra.kafka;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaAdmin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Polls Kafka committed offsets vs broker end offsets for configured consumer groups
 * and exports per-topic-partition consumer lag gauges to Micrometer/Prometheus.
 */
public final class KafkaConsumerLagMonitor {

    private static final Logger log = LoggerFactory.getLogger(KafkaConsumerLagMonitor.class);

    private final KafkaAdmin kafkaAdmin;
    private final MeterRegistry meterRegistry;
    private final List<String> consumerGroups;
    private final Map<String, AtomicLong> partitionLagGauges = new ConcurrentHashMap<>();

    public KafkaConsumerLagMonitor(
            KafkaAdmin kafkaAdmin,
            MeterRegistry meterRegistry,
            List<String> consumerGroups
    ) {
        this.kafkaAdmin = kafkaAdmin;
        this.meterRegistry = meterRegistry;
        this.consumerGroups = consumerGroups == null ? List.of() : List.copyOf(consumerGroups);
    }

    public Map<String, Long> refreshLagMetrics() {
        Map<String, Long> snapshot = new HashMap<>();
        if (consumerGroups.isEmpty()) {
            return snapshot;
        }
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            for (String groupId : consumerGroups) {
                Map<TopicPartition, OffsetAndMetadata> committed = admin
                        .listConsumerGroupOffsets(groupId)
                        .partitionsToOffsetAndMetadata()
                        .get(5, TimeUnit.SECONDS);

                if (committed == null || committed.isEmpty()) {
                    continue;
                }

                Map<TopicPartition, OffsetSpec> endSpec = new HashMap<>();
                for (TopicPartition tp : committed.keySet()) {
                    endSpec.put(tp, OffsetSpec.latest());
                }

                var endOffsets = admin.listOffsets(endSpec).all().get(5, TimeUnit.SECONDS);
                for (Map.Entry<TopicPartition, OffsetAndMetadata> entry : committed.entrySet()) {
                    TopicPartition tp = entry.getKey();
                    long committedOffset = entry.getValue() != null ? entry.getValue().offset() : 0L;
                    var endInfo = endOffsets.get(tp);
                    long endOffset = endInfo != null ? endInfo.offset() : committedOffset;
                    long lag = Math.max(0L, endOffset - committedOffset);

                    String key = groupId + ":" + tp.topic() + ":" + tp.partition();
                    snapshot.put(key, lag);
                    AtomicLong gaugeHolder = partitionLagGauges.computeIfAbsent(key, ignored -> {
                        AtomicLong holder = new AtomicLong(lag);
                        Gauge.builder("oozly.kafka.consumer.lag", holder, AtomicLong::get)
                                .tags(Tags.of(
                                        "group", groupId,
                                        "topic", tp.topic(),
                                        "partition", String.valueOf(tp.partition())
                                ))
                                .register(meterRegistry);
                        return holder;
                    });
                    gaugeHolder.set(lag);
                }
            }
        } catch (Exception ex) {
            log.debug("Unable to refresh Kafka consumer lag metrics: {}", ex.getMessage());
        }
        return snapshot;
    }
}
