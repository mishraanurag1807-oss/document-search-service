package com.example.searchservice.api.web.dto;

import com.example.searchservice.common.entity.Document;
import com.example.searchservice.common.entity.DocumentStatus;
import com.example.searchservice.common.entity.Permission;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

public record DocumentResponse(
        UUID id,
        String tenantId,
        String title,
        String content,
        List<String> tags,
        List<PermissionRequest> permissions,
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
                document.getPermissions().stream()
                        .map(p -> new PermissionRequest(p.getPrincipalId(), p.getRole()))
                        .collect(Collectors.toList()),
                document.getStatus(),
                document.getCreatedAt(),
                document.getUpdatedAt()
        );
    }
}
