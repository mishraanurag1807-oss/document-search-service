package com.example.searchservice.worker.replica;

import java.util.List;
import java.util.UUID;

/**
 * Current document state as read from the read replica — this is what a
 * thin DocumentIndexEvent gets turned into before indexing. Deliberately
 * not the JPA Document entity: this is a plain read-side projection over a
 * plain JDBC query against a *different* datasource than the one the JPA
 * EntityManager (bound to the primary) manages, so mixing the two would be
 * confusing at best.
 */
public record DocumentSnapshot(
        UUID id,
        String tenantId,
        String title,
        String content,
        List<String> tags,
        List<PermissionRecord> permissions,
        String status
) {
    public record PermissionRecord(String principalId, String role) {
    }
}
