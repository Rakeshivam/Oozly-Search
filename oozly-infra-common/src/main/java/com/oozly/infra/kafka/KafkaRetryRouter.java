package com.oozly.infra.kafka;

import com.oozly.contracts.events.KafkaTopics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Routes transient Kafka processing errors through bounded retry topics (.retry.1, .retry.2)
 * before dead-lettering exhausted poison messages to .dlq.
 */
public final class KafkaRetryRouter {

    private static final Logger log = LoggerFactory.getLogger(KafkaRetryRouter.class);

    public static final String HEADER_RETRY_ATTEMPT = "x-oozly-retry-attempt";
    public static final String HEADER_ORIGINAL_TOPIC = "x-oozly-original-topic";
    public static final String HEADER_NEXT_ATTEMPT_AT = "x-oozly-next-attempt-at";
    public static final String HEADER_FAILURE_REASON = "x-oozly-failure-reason";

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final int maxRetryTopics;
    private final List<Duration> retryDelays;
    private final Clock clock;

    public KafkaRetryRouter(KafkaTemplate<String, String> kafkaTemplate) {
        this(kafkaTemplate, 2, List.of(Duration.ofSeconds(1), Duration.ofSeconds(5)), Clock.systemUTC());
    }

    public KafkaRetryRouter(
            KafkaTemplate<String, String> kafkaTemplate,
            int maxRetryTopics,
            List<Duration> retryDelays,
            Clock clock
    ) {
        this.kafkaTemplate = kafkaTemplate;
        this.maxRetryTopics = maxRetryTopics;
        this.retryDelays = retryDelays;
        this.clock = clock;
    }

    public RouteDecision handleFailure(ConsumerRecord<String, String> record, String baseTopic, Throwable failure) {
        int currentAttempt = readIntHeader(record, HEADER_RETRY_ATTEMPT, 0);
        int nextAttempt = currentAttempt + 1;
        String reason = failure != null && failure.getMessage() != null
                ? failure.getMessage()
                : (failure != null ? failure.getClass().getSimpleName() : "unknown");

        RecordHeaders headers = new RecordHeaders();
        headers.add(HEADER_ORIGINAL_TOPIC, baseTopic.getBytes(StandardCharsets.UTF_8));
        headers.add(HEADER_FAILURE_REASON, reason.getBytes(StandardCharsets.UTF_8));

        if (nextAttempt <= maxRetryTopics) {
            Duration delay = retryDelays.get(Math.min(nextAttempt - 1, retryDelays.size() - 1));
            Instant nextAttemptAt = clock.instant().plus(delay);
            headers.add(HEADER_RETRY_ATTEMPT, String.valueOf(nextAttempt).getBytes(StandardCharsets.UTF_8));
            headers.add(HEADER_NEXT_ATTEMPT_AT, String.valueOf(nextAttemptAt.toEpochMilli()).getBytes(StandardCharsets.UTF_8));

            String retryTopic = KafkaTopics.retryTopic(baseTopic, nextAttempt);
            kafkaTemplate.send(new ProducerRecord<>(retryTopic, null, record.key(), record.value(), headers));
            log.warn("Routed failed message key={} from {} to {} (attempt {})",
                    record.key(), record.topic(), retryTopic, nextAttempt);
            return new RouteDecision(true, retryTopic, nextAttempt);
        }

        headers.add(HEADER_RETRY_ATTEMPT, String.valueOf(currentAttempt).getBytes(StandardCharsets.UTF_8));
        String dlqTopic = KafkaTopics.dlqTopic(baseTopic);
        kafkaTemplate.send(new ProducerRecord<>(dlqTopic, null, record.key(), record.value(), headers));
        log.error("Exhausted {} retries for key={}; routed to DLQ {}: {}",
                maxRetryTopics, record.key(), dlqTopic, reason);
        return new RouteDecision(false, dlqTopic, currentAttempt);
    }

    public void awaitRetryBackoffIfDue(ConsumerRecord<?, ?> record) {
        long nextEpochMillis = readLongHeader(record, HEADER_NEXT_ATTEMPT_AT, 0L);
        if (nextEpochMillis <= 0L) {
            return;
        }
        long waitMillis = nextEpochMillis - clock.instant().toEpochMilli();
        if (waitMillis > 0L) {
            try {
                Thread.sleep(Math.min(waitMillis, 30_000L));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static int readIntHeader(ConsumerRecord<?, ?> record, String name, int defaultValue) {
        Header header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(new String(header.value(), StandardCharsets.UTF_8));
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static long readLongHeader(ConsumerRecord<?, ?> record, String name, long defaultValue) {
        Header header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(new String(header.value(), StandardCharsets.UTF_8));
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    public record RouteDecision(boolean routedToRetry, String destinationTopic, int attempt) {
    }
}
