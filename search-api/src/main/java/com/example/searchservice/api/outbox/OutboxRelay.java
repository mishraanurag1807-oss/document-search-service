package com.example.searchservice.api.outbox;

import com.example.searchservice.common.event.DocumentIndexEvent;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Polls document_outbox and publishes each row to Kafka as a thin
 * DocumentIndexEvent, deleting the row only after Kafka accepts it. This is
 * the only thing that actually talks to Kafka on the write path now —
 * DocumentService just writes an outbox row inside its own transaction and
 * is done.
 *
 * At-least-once delivery: if this process crashes between a successful
 * Kafka send and the delete, the row gets republished on the next poll.
 * That's safe because indexer-worker's writes are idempotent upserts keyed
 * by document id — reprocessing the same event twice is a no-op, not a
 * correctness bug.
 */
@Component
@Slf4j
public class OutboxRelay {

    private final DocumentOutboxRepository outboxRepository;
    private final KafkaTemplate<String, DocumentIndexEvent> kafkaTemplate;
    private final String liveTopic;
    private final String bootstrapTopic;
    private final int batchSize;

    public OutboxRelay(DocumentOutboxRepository outboxRepository,
                        KafkaTemplate<String, DocumentIndexEvent> kafkaTemplate,
                        @Value("${app.kafka.topic}") String liveTopic,
                        @Value("${app.kafka.bootstrap-topic}") String bootstrapTopic,
                        @Value("${app.outbox.batch-size:100}") int batchSize) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.liveTopic = liveTopic;
        this.bootstrapTopic = bootstrapTopic;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:500}")
    public void relay() {
        List<DocumentOutboxEntry> batch = outboxRepository.findBatch(PageRequest.of(0, batchSize));
        for (DocumentOutboxEntry entry : batch) {
            try {
                publishOne(entry);
            } catch (Exception e) {
                // Row stays in the outbox; next poll retries it. A struggling
                // or down broker trips the "kafkaPublish" circuit breaker,
                // which fails fast for the rest of this batch instead of
                // letting every remaining row wait out its own timeout.
                log.error("Outbox relay failed to publish {} for document {}, will retry next poll: {}",
                        entry.getActionType(), entry.getDocumentId(), e.getMessage());
            }
        }
    }

    @CircuitBreaker(name = "kafkaPublish")
    @Transactional
    void publishOne(DocumentOutboxEntry entry) throws Exception {
        DocumentIndexEvent event = DocumentIndexEvent.builder()
                .documentId(entry.getDocumentId())
                .tenantId(entry.getTenantId())
                .actionType(entry.getActionType())
                .occurredAt(entry.getOccurredAt())
                .build();
        String topic = entry.getSource() == EventSource.BOOTSTRAP ? bootstrapTopic : liveTopic;
        kafkaTemplate.send(topic, entry.getTenantId(), event).get();
        outboxRepository.delete(entry);
    }
}
