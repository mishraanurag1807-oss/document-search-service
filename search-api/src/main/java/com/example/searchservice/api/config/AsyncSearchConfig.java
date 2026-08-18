package com.example.searchservice.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dedicated pool for fanning out the keyword + kNN legs of hybrid search
 * concurrently (see SearchOrchestrator.hybridSearch) — kept separate from
 * the servlet container's request-handling threads so a burst of hybrid
 * queries can't starve the pool other requests run on.
 */
@Configuration
public class AsyncSearchConfig {

    @Bean
    public ExecutorService searchExecutor() {
        return Executors.newFixedThreadPool(8);
    }
}
