package com.example.searchservice.api.service;

import com.example.searchservice.common.event.DocumentIndexEvent;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes to Kafka keyed by tenantId so all of one tenant's events land
 * on the same partition and indexer-worker processes them in order.
 * Wrapped with a circuit breaker + retry (named "kafkaPublish") so a
 * struggling broker degrades the write path gracefully instead of hanging
 * every request.
 */
@Component
@Slf4j
public class DocumentEventPublisher {

    private final KafkaTemplate<String, DocumentIndexEvent> kafkaTemplate;
    private final String topic;

    public DocumentEventPublisher(KafkaTemplate<String, DocumentIndexEvent> kafkaTemplate,
                                   @Value("${app.kafka.topic}") String topic) {
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
    }

    @CircuitBreaker(name = "kafkaPublish", fallbackMethod = "publishFallback")
    @Retry(name = "kafkaPublish")
    public void publish(DocumentIndexEvent event) {
        kafkaTemplate.send(topic, event.getTenantId(), event);
    }

    @SuppressWarnings("unused")
    private void publishFallback(DocumentIndexEvent event, Throwable throwable) {
        // Document is already durably persisted in Postgres with status=PENDING;
        // it will simply stay out of the search index until this is replayed
        // (production hardening: an outbox-relay poller as a backstop).
        log.error("Failed to publish index event for document {} (tenant {}): {}",
                event.getDocumentId(), event.getTenantId(), throwable.getMessage());
    }
}
