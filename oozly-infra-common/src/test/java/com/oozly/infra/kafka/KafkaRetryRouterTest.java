package com.oozly.infra.kafka;

import com.oozly.contracts.events.KafkaTopics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class KafkaRetryRouterTest {

    @Test
    void shouldRouteToRetryTopicsThenDlqWhenAttemptsExhausted() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        Clock fixed = Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC);
        KafkaRetryRouter router = new KafkaRetryRouter(
                template, 2, List.of(Duration.ofSeconds(1), Duration.ofSeconds(5)), fixed);

        ConsumerRecord<String, String> initial = new ConsumerRecord<>(
                KafkaTopics.DOC_PROCESSED, 0, 10L, "0", "{\"doc\":1}");

        KafkaRetryRouter.RouteDecision d1 = router.handleFailure(initial, KafkaTopics.DOC_PROCESSED,
                new IllegalStateException("transient io"));
        assertThat(d1.routedToRetry()).isTrue();
        assertThat(d1.destinationTopic()).isEqualTo("doc.processed.retry.1");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template).send(captor.capture());

        ProducerRecord<String, String> retry1Msg = captor.getValue();
        ConsumerRecord<String, String> retry2Input = new ConsumerRecord<>(
                retry1Msg.topic(), 0, 1L, retry1Msg.key(), retry1Msg.value());
        retry2Input.headers().add(KafkaRetryRouter.HEADER_RETRY_ATTEMPT, "2".getBytes(StandardCharsets.UTF_8));

        KafkaRetryRouter.RouteDecision dDlq = router.handleFailure(retry2Input, KafkaTopics.DOC_PROCESSED,
                new IllegalStateException("poison pill"));
        assertThat(dDlq.routedToRetry()).isFalse();
        assertThat(dDlq.destinationTopic()).isEqualTo(KafkaTopics.DOC_PROCESSED_DLQ);
    }
}
