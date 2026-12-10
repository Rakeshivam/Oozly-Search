package com.oozly.crawler.coordinator.kafka;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.CrawlFetchOutcomeEvent;
import com.oozly.contracts.events.CrawlLinksDiscoveredEvent;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.crawler.coordinator.service.CoordinatorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
public class CoordinatorKafkaListener {

    private static final Logger log = LoggerFactory.getLogger(CoordinatorKafkaListener.class);

    private static final TypeReference<EventEnvelope<CrawlLinksDiscoveredEvent>> LINKS_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<EventEnvelope<CrawlFetchOutcomeEvent>> OUTCOME_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final CoordinatorService coordinatorService;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public CoordinatorKafkaListener(
            ObjectMapper objectMapper,
            CoordinatorService coordinatorService,
            KafkaTemplate<String, String> kafkaTemplate
    ) {
        this.objectMapper = objectMapper;
        this.coordinatorService = coordinatorService;
        this.kafkaTemplate = kafkaTemplate;
    }

    @KafkaListener(topics = KafkaTopics.CRAWL_LINKS_DISCOVERED, groupId = "crawler-coordinator-links-cg")
    public void onLinksDiscovered(String rawJson, Acknowledgment ack) {
        try {
            EventEnvelope<CrawlLinksDiscoveredEvent> envelope = objectMapper.readValue(rawJson, LINKS_TYPE);
            coordinatorService.recordDiscoveredLinks("crawler-coordinator-links-cg", envelope.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            log.error("Routing malformed/failed discovered-links message to DLQ: {}", ex.getMessage());
            kafkaTemplate.send(KafkaTopics.CRAWL_LINKS_DISCOVERED_DLQ, rawJson);
            ack.acknowledge();
        }
    }

    @KafkaListener(topics = KafkaTopics.CRAWL_FETCH_OUTCOME, groupId = "crawler-coordinator-outcome-cg")
    public void onFetchOutcome(String rawJson, Acknowledgment ack) {
        try {
            EventEnvelope<CrawlFetchOutcomeEvent> envelope = objectMapper.readValue(rawJson, OUTCOME_TYPE);
            coordinatorService.handleFetchOutcome("crawler-coordinator-outcome-cg", envelope.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            log.error("Routing malformed/failed fetch-outcome message to DLQ: {}", ex.getMessage());
            kafkaTemplate.send(KafkaTopics.CRAWL_FETCH_OUTCOME_DLQ, rawJson);
            ack.acknowledge();
        }
    }
}
