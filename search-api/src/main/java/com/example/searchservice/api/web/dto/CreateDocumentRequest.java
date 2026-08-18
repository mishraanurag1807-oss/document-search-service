package com.example.searchservice.api.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CreateDocumentRequest(
        @NotBlank @Size(max = 1024) String title,
        @NotBlank String content,
        List<String> tags,
        List<PermissionRequest> permissions
) {
}
