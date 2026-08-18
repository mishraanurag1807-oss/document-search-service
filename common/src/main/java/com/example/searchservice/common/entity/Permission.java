package com.example.searchservice.common.entity;

import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A single ACL grant on a document: principalId has role on it. Stored as
 * document_permissions rows in Postgres, and mapped `nested` (not a plain
 * array) in Elasticsearch so a query can require principalId AND role to
 * match on the *same* grant — see ARCHITECTURE.md "Nested field" section.
 */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class Permission {
    private String principalId;
    private String role;
}
