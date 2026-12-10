package com.oozly.shard;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(ShardNodeProperties.class)
public class SearchShardNodeApplication {

    public static void main(String[] args) {
        SpringApplication.run(SearchShardNodeApplication.class, args);
    }
}
