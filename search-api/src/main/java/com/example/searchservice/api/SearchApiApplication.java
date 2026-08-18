package com.example.searchservice.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.example.searchservice")
@EntityScan({"com.example.searchservice.common.entity", "com.example.searchservice.api.outbox"})
@EnableJpaRepositories({"com.example.searchservice.api.repository", "com.example.searchservice.api.outbox"})
@EnableScheduling
public class SearchApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(SearchApiApplication.class, args);
    }
}
