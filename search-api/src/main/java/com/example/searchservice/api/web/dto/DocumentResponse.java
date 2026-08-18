package com.example.searchservice.api.web.dto;

import com.example.searchservice.common.entity.Document;
import com.example.searchservice.common.entity.DocumentStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DocumentResponse(
        UUID id,
        String tenantId,
        String title,
        String content,
        List<String> tags,
        DocumentStatus status,
        Instant createdAt,
        Instant updatedAt
) {
    public static DocumentResponse from(Document document) {
        return new DocumentResponse(
                document.getId(),
                document.getTenantId(),
                document.getTitle(),
                document.getContent(),
                document.getTags(),
                document.getStatus(),
                document.getCreatedAt(),
                document.getUpdatedAt()
        );
    }
}
