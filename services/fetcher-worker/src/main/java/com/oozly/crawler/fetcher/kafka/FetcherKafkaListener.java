package com.oozly.crawler.fetcher.kafka;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.CrawlUrlScheduledEvent;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.crawler.fetcher.service.FetcherPipelineService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
public class FetcherKafkaListener {

    private static final Logger log = LoggerFactory.getLogger(FetcherKafkaListener.class);
    private static final TypeReference<EventEnvelope<CrawlUrlScheduledEvent>> SCHEDULED_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final FetcherPipelineService pipelineService;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public FetcherKafkaListener(
            ObjectMapper objectMapper,
            FetcherPipelineService pipelineService,
            KafkaTemplate<String, String> kafkaTemplate
    ) {
        this.objectMapper = objectMapper;
        this.pipelineService = pipelineService;
        this.kafkaTemplate = kafkaTemplate;
    }

    @KafkaListener(topics = KafkaTopics.CRAWL_URL_SCHEDULED, groupId = "fetcher-worker-cg")
    public void onUrlScheduled(String rawJson, Acknowledgment ack) {
        try {
            EventEnvelope<CrawlUrlScheduledEvent> envelope = objectMapper.readValue(rawJson, SCHEDULED_TYPE);
            pipelineService.processScheduledUrl(envelope.payload());
            ack.acknowledge();
        } catch (Exception ex) {
            log.error("Routing invalid scheduled crawl message to DLQ: {}", ex.getMessage());
            kafkaTemplate.send(KafkaTopics.CRAWL_URL_SCHEDULED_DLQ, rawJson);
            ack.acknowledge();
        }
    }
}
