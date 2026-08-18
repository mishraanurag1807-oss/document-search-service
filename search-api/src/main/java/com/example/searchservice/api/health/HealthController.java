package com.example.searchservice.api.health;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Plain /health endpoint (distinct from /actuator/health) that surfaces the
 * same aggregated status the assignment spec asks for directly, combining
 * Postgres/Redis (built-in Boot indicators) with the custom Elasticsearch,
 * Kafka, and Qdrant indicators above.
 */
@RestController
public class HealthController {

    private final HealthEndpoint healthEndpoint;
    private final String version;

    public HealthController(HealthEndpoint healthEndpoint, @Value("${app.version}") String version) {
        this.healthEndpoint = healthEndpoint;
        this.version = version;
    }

    @GetMapping("/health")
    public HealthComponent health() {
        return healthEndpoint.health();
    }

    /**
     * Identifies which deployment (blue/green) served a request — used by
     * the blue-green demo (docs/blue_green/) to prove traffic actually
     * moved during a cutover, not just that the containers are running.
     */
    @GetMapping("/version")
    public Map<String, String> version() {
        return Map.of("version", version);
    }
}
