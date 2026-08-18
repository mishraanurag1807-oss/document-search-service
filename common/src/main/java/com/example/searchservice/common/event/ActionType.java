package com.example.searchservice.common.event;

/**
 * Distinguishes *why* a document needs reprocessing, so indexer-worker can
 * skip expensive work it doesn't need: CONTENT_UPDATED recomputes the
 * embedding and does a full Elasticsearch reindex; METADATA_UPDATED (tags/
 * permissions only) does a cheap partial ES update and never touches the
 * embedding. CREATE and CONTENT_UPDATED are handled identically today (both
 * need a full index + embedding) but are kept distinct because production
 * hardening (e.g. skipping re-embedding for a no-op content edit) hooks in
 * here.
 */
public enum ActionType {
    CREATE,
    CONTENT_UPDATED,
    METADATA_UPDATED,
    DELETE
}
