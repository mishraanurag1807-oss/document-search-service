package com.example.searchservice.api.web.dto;

import java.util.List;

/**
 * All fields optional (partial update / PATCH semantics). Whether title or
 * content is present determines the emitted event's ActionType — see
 * DocumentService.update(): if either is set, the embedding must be
 * recomputed (CONTENT_UPDATED, full ES reindex); if only tags/permissions
 * are set, indexer-worker does a cheap partial ES update instead
 * (METADATA_UPDATED, embedding untouched).
 */
public record UpdateDocumentRequest(
        String title,
        String content,
        List<String> tags,
        List<PermissionRequest> permissions
) {
}
