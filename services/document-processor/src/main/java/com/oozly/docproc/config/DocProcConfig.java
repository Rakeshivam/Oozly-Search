package com.oozly.docproc.config;

import com.oozly.docproc.DocProcProperties;
import com.oozly.docproc.core.extract.DocumentExtractionPipeline;
import com.oozly.infra.kafka.KafkaConsumerLagMonitor;
import com.oozly.infra.kafka.KafkaRetryRouter;
import io.micrometer.core.instrument.MeterRegistry;
import io.minio.MinioClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Clock;
import java.util.List;

@Configuration
public class DocProcConfig {

    @Bean
    public Clock docProcClock() {
        return Clock.systemUTC();
    }

    @Bean
    public DocumentExtractionPipeline documentExtractionPipeline() {
        return new DocumentExtractionPipeline();
    }

    @Bean
    public MinioClient minioClient(DocProcProperties props) {
        return MinioClient.builder()
                .endpoint(props.minioEndpoint())
                .credentials(props.minioAccessKey(), props.minioSecretKey())
                .build();
    }

    @Bean
    public KafkaRetryRouter docProcRetryRouter(KafkaTemplate<String, String> kafkaTemplate, Clock docProcClock) {
        return new KafkaRetryRouter(kafkaTemplate, 2,
                List.of(java.time.Duration.ofMillis(250), java.time.Duration.ofSeconds(1)), docProcClock);
    }

    @Bean
    public KafkaConsumerLagMonitor docProcLagMonitor(KafkaAdmin kafkaAdmin, MeterRegistry meterRegistry) {
        return new KafkaConsumerLagMonitor(kafkaAdmin, meterRegistry, List.of("document-processor-cg"));
    }
}
