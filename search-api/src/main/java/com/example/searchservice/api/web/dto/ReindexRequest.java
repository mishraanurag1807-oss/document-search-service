package com.example.searchservice.api.web.dto;

import jakarta.validation.constraints.NotBlank;

import java.time.Instant;

/**
 * fromUpdatedAt/toUpdatedAt default to "everything" / "now" — pass a
 * narrower window for the common emergency case ("replay the last N hours
 * after an ES outage") without needing a full-tenant table scan.
 */
public record ReindexRequest(
        @NotBlank String tenantId,
        Instant fromUpdatedAt,
        Instant toUpdatedAt
) {
}
