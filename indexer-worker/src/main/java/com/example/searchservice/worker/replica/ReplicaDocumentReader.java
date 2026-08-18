package com.example.searchservice.worker.replica;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Reads current document state from the replica for the thin-event
 * fetch-on-process pattern (see DocumentIndexEvent's Javadoc). This is the
 * one place in the system that deliberately tolerates Postgres replication
 * lag: if a document was just written and the event races ahead of
 * replication, this returns stale or absent data for a brief window. That's
 * an accepted trade-off here — indexer-worker's whole job is already
 * eventually-consistent index building, so a few extra milliseconds of lag
 * on top of that doesn't change the system's consistency story. Contrast
 * with search-api's GET /documents/{id}, which deliberately reads the
 * primary because it must reflect a write that was just accepted.
 */
@Component
public class ReplicaDocumentReader {

    private final JdbcTemplate replicaJdbcTemplate;

    public ReplicaDocumentReader(@Qualifier("replicaJdbcTemplate") JdbcTemplate replicaJdbcTemplate) {
        this.replicaJdbcTemplate = replicaJdbcTemplate;
    }

    public Optional<DocumentSnapshot> findById(UUID documentId) {
        List<DocumentSnapshot> rows = replicaJdbcTemplate.query(
                "SELECT id, tenant_id, title, content, status FROM documents WHERE id = ?",
                (rs, rowNum) -> new DocumentSnapshot(
                        UUID.fromString(rs.getString("id")),
                        rs.getString("tenant_id"),
                        rs.getString("title"),
                        rs.getString("content"),
                        List.of(),
                        List.of(),
                        rs.getString("status")
                ),
                documentId
        );
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        DocumentSnapshot base = rows.get(0);

        List<String> tags = replicaJdbcTemplate.query(
                "SELECT tag FROM document_tags WHERE document_id = ?",
                (rs, rowNum) -> rs.getString("tag"),
                documentId
        );

        List<DocumentSnapshot.PermissionRecord> permissions = replicaJdbcTemplate.query(
                "SELECT principal_id, role FROM document_permissions WHERE document_id = ?",
                (rs, rowNum) -> new DocumentSnapshot.PermissionRecord(rs.getString("principal_id"), rs.getString("role")),
                documentId
        ).stream().collect(Collectors.toList());

        return Optional.of(new DocumentSnapshot(
                base.id(), base.tenantId(), base.title(), base.content(), tags, permissions, base.status()));
    }
}
