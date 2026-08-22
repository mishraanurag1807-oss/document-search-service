package com.example.searchservice.api.outbox;

import com.example.searchservice.common.event.ActionType;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Writes an outbox row. Must always be called from inside the same
 * @Transactional method that mutates the document — that's the entire
 * point (atomicity with the document write), not a suggestion.
 */
@Component
public class OutboxWriter {

    private final DocumentOutboxRepository outboxRepository;

    public OutboxWriter(DocumentOutboxRepository outboxRepository) {
        this.outboxRepository = outboxRepository;
    }

    public void write(UUID documentId, String tenantId, ActionType actionType) {
        write(documentId, tenantId, actionType, EventSource.LIVE);
    }

    public void write(UUID documentId, String tenantId, ActionType actionType, EventSource source) {
        outboxRepository.save(DocumentOutboxEntry.builder()
                .documentId(documentId)
                .tenantId(tenantId)
                .actionType(actionType)
                .source(source)
                .occurredAt(Instant.now())
                .build());
    }
}
