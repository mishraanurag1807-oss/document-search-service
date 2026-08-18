package com.example.searchservice.common.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Payload published to the "document-events" Kafka topic (keyed by
 * tenantId, so all events for one tenant land on the same partition and
 * are processed in order by indexer-worker).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocumentIndexEvent {
    private EventType eventType;
    private UUID documentId;
    private String tenantId;
    private String title;
    private String content;
    private List<String> tags;
    private Instant occurredAt;
}
