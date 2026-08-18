package com.example.searchservice.api.health;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class QdrantHealthIndicator implements HealthIndicator {

    private final RestClient qdrantRestClient;

    public QdrantHealthIndicator(RestClient qdrantRestClient) {
        this.qdrantRestClient = qdrantRestClient;
    }

    @Override
    public Health health() {
        try {
            String body = qdrantRestClient.get()
                    .uri("/collections")
                    .retrieve()
                    .body(String.class);
            return Health.up().withDetail("collections", body).build();
        } catch (Exception e) {
            return Health.down(e).build();
        }
    }
}
