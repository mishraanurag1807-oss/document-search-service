package com.example.searchservice.common.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * A thin, notification-only event: "document X changed, here's why" — not
 * the document itself. indexer-worker fetches current state from Postgres
 * (the source of truth) when it processes the event, rather than trusting
 * whatever content the event happened to carry.
 *
 * This is deliberate, not an oversight: a fat event (carrying title/content/
 * tags directly) is smaller to implement but can go stale — if two updates
 * to the same document race, an older queued event can overwrite a newer
 * one with old content. Fetching current state at process time is
 * self-correcting regardless of event ordering. The cost is a Postgres read
 * per event, which is exactly why that read goes to a replica (see
 * indexer-worker's ReplicaDocumentReader), not the primary.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocumentIndexEvent {
    private UUID documentId;
    private String tenantId;
    private ActionType actionType;
    private Instant occurredAt;
}
