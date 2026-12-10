package com.oozly.indexmgr;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(IndexManagerProperties.class)
public class IndexManagerApplication {

    public static void main(String[] args) {
        SpringApplication.run(IndexManagerApplication.class, args);
    }
}
