package com.oozly.indexer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(IndexerProperties.class)
public class IndexingWorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(IndexingWorkerApplication.class, args);
    }
}
