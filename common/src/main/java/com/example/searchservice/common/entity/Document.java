package com.example.searchservice.common.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * System-of-record row for a document. Postgres is the durable, strongly
 * consistent store; the search index (Elasticsearch/Qdrant) is an
 * eventually-consistent projection built asynchronously by indexer-worker.
 */
@Entity
@Table(name = "documents", indexes = {
        @Index(name = "idx_documents_tenant", columnList = "tenant_id"),
        @Index(name = "idx_documents_tenant_status", columnList = "tenant_id,status")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Document {

    @Id
    @Builder.Default
    private UUID id = UUID.randomUUID();

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false, columnDefinition = "text")
    private String content;

    // EAGER: tags are small and always needed alongside the document (e.g. in
    // DocumentResponse), and open-in-view is disabled, so a LAZY collection
    // would throw LazyInitializationException once accessed in the controller.
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "document_tags", joinColumns = @JoinColumn(name = "document_id"))
    @Column(name = "tag")
    @Builder.Default
    private List<String> tags = new ArrayList<>();

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "document_permissions", joinColumns = @JoinColumn(name = "document_id"))
    @Builder.Default
    private List<Permission> permissions = new ArrayList<>();

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private DocumentStatus status = DocumentStatus.PENDING;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
