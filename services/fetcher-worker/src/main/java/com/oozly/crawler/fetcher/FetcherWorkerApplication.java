package com.oozly.crawler.fetcher;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(FetcherProperties.class)
public class FetcherWorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(FetcherWorkerApplication.class, args);
    }
}
