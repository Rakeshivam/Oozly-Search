package com.oozly.query;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(QueryCoordinatorProperties.class)
public class QueryCoordinatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(QueryCoordinatorApplication.class, args);
    }
}
