package com.oozly.shard.kafka;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.IndexGenerationPublishedEvent;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.shard.service.ShardReplicaService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
public class ShardGenerationListener {

    private static final Logger log = LoggerFactory.getLogger(ShardGenerationListener.class);
    private static final TypeReference<EventEnvelope<IndexGenerationPublishedEvent>> GEN_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final ShardReplicaService replicaService;

    public ShardGenerationListener(ObjectMapper objectMapper, ShardReplicaService replicaService) {
        this.objectMapper = objectMapper;
        this.replicaService = replicaService;
    }

    @KafkaListener(
            topics = KafkaTopics.INDEX_GENERATION_PUBLISHED,
            groupId = "search-shard-node-${oozly.shard.replica-id}"
    )
    public void onGenerationPublished(ConsumerRecord<String, String> record, Acknowledgment ack) {
        try {
            EventEnvelope<IndexGenerationPublishedEvent> env = objectMapper.readValue(record.value(), GEN_TYPE);
            replicaService.onGenerationPublished(env.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            log.error("Failed applying published generation on replica: {}", ex.getMessage());
        }
    }
}
