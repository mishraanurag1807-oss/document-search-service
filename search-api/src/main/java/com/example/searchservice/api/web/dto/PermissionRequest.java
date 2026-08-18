package com.example.searchservice.api.web.dto;

import jakarta.validation.constraints.NotBlank;

public record PermissionRequest(
        @NotBlank String principalId,
        @NotBlank String role
) {
}
