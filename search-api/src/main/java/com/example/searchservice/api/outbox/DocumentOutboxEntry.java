package com.example.searchservice.api.outbox;

import com.example.searchservice.common.event.ActionType;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * A row here and the document mutation it describes are written in the
 * same transaction (see DocumentService), so "the write happened" and "an
 * event will eventually be published" are atomic — this is what closes the
 * dual-write gap a direct Postgres-write-then-Kafka-publish has. OutboxRelay
 * deletes each row only after Kafka accepts it.
 */
@Entity
@Table(name = "document_outbox")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocumentOutboxEntry {

    @Id
    @Builder.Default
    private UUID id = UUID.randomUUID();

    private UUID documentId;
    private String tenantId;

    @Enumerated(EnumType.STRING)
    private ActionType actionType;

    @Enumerated(EnumType.STRING)
    @Builder.Default
    private EventSource source = EventSource.LIVE;

    @Builder.Default
    private Instant occurredAt = Instant.now();
}
