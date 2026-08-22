package com.example.searchservice.api.outbox;

/**
 * Which Kafka topic an outbox row's event gets published to (see
 * OutboxRelay). LIVE is real user traffic (create/update/delete) and must
 * never wait behind a bulk operation. BOOTSTRAP is an operator-triggered
 * replay (BootstrapService) that can be arbitrarily large — routing it to
 * its own topic keeps a big backfill from sitting in front of, or
 * interleaved with, real-time events on document-events.
 */
public enum EventSource {
    LIVE,
    BOOTSTRAP
}
