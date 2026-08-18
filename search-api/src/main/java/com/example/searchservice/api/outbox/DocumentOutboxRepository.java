package com.example.searchservice.api.outbox;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface DocumentOutboxRepository extends JpaRepository<DocumentOutboxEntry, UUID> {

    @Query("select o from DocumentOutboxEntry o order by o.occurredAt asc")
    List<DocumentOutboxEntry> findBatch(Pageable pageable);
}
