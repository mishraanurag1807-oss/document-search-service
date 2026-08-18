package com.example.searchservice.api.web.dto;

import com.example.searchservice.common.entity.DocumentStatus;

import java.util.UUID;

public record CreateDocumentResponse(UUID id, DocumentStatus status) {
}
