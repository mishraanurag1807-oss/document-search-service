package com.example.searchservice.api.health;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.cluster.HealthResponse;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component
public class ElasticsearchHealthIndicator implements HealthIndicator {

    private final ElasticsearchClient client;

    public ElasticsearchHealthIndicator(ElasticsearchClient client) {
        this.client = client;
    }

    @Override
    public Health health() {
        try {
            HealthResponse response = client.cluster().health();
            Health.Builder builder = "red".equalsIgnoreCase(response.status().jsonValue()) ? Health.down() : Health.up();
            return builder
                    .withDetail("clusterStatus", response.status().jsonValue())
                    .withDetail("numberOfNodes", response.numberOfNodes())
                    .build();
        } catch (Exception e) {
            return Health.down(e).build();
        }
    }
}
