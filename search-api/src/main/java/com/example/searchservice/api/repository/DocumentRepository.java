package com.example.searchservice.api.repository;

import com.example.searchservice.common.entity.Document;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<Document, UUID> {

    // Every finder is tenant-scoped in its name/query to make it impossible
    // to accidentally leak another tenant's document by id guessing.
    Optional<Document> findByIdAndTenantId(UUID id, String tenantId);

    // Backs the bootstrap/backfill endpoint (BootstrapService) — reindexing
    // by tenant + a time range so an operator can replay "everything
    // touched in the last N hours" without a full-table scan.
    Page<Document> findByTenantIdAndUpdatedAtBetween(String tenantId, Instant from, Instant to, Pageable pageable);
}
