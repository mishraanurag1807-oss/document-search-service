package com.example.searchservice.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication(scanBasePackages = "com.example.searchservice")
@EntityScan("com.example.searchservice.common.entity")
@EnableJpaRepositories("com.example.searchservice.worker.repository")
public class IndexerWorkerApplication {
    public static void main(String[] args) {
        SpringApplication.run(IndexerWorkerApplication.class, args);
    }
}
