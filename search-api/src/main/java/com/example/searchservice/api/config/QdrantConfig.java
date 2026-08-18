package com.example.searchservice.api.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Qdrant has a simple JSON REST API, so we talk to it with Spring's
 * RestClient rather than pulling in a dedicated client library/version to
 * track. Used for the optional semantic-search path (mode=semantic).
 */
@Configuration
public class QdrantConfig {

    @Bean
    public RestClient qdrantRestClient(@Value("${app.qdrant.host}") String host,
                                        @Value("${app.qdrant.port}") int port) {
        return RestClient.builder()
                .baseUrl("http://" + host + ":" + port)
                .build();
    }
}
