package com.example.searchservice.worker.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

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
