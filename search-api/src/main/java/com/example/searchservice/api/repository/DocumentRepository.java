package com.example.searchservice.api.repository;

import com.example.searchservice.common.entity.Document;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<Document, UUID> {

    // Every finder is tenant-scoped in its name/query to make it impossible
    // to accidentally leak another tenant's document by id guessing.
    Optional<Document> findByIdAndTenantId(UUID id, String tenantId);
}
