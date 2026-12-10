package com.oozly.crawler.coordinator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(CoordinatorProperties.class)
public class CrawlerCoordinatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(CrawlerCoordinatorApplication.class, args);
    }
}
