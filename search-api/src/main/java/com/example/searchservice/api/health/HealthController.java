package com.example.searchservice.api.health;

import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Plain /health endpoint (distinct from /actuator/health) that surfaces the
 * same aggregated status the assignment spec asks for directly, combining
 * Postgres/Redis (built-in Boot indicators) with the custom Elasticsearch,
 * Kafka, and Qdrant indicators above.
 */
@RestController
public class HealthController {

    private final HealthEndpoint healthEndpoint;

    public HealthController(HealthEndpoint healthEndpoint) {
        this.healthEndpoint = healthEndpoint;
    }

    @GetMapping("/health")
    public HealthComponent health() {
        return healthEndpoint.health();
    }
}
