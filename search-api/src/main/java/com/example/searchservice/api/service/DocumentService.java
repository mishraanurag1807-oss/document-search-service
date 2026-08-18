package com.example.searchservice.api.service;

import com.example.searchservice.api.exception.DocumentNotFoundException;
import com.example.searchservice.api.outbox.OutboxWriter;
import com.example.searchservice.api.repository.DocumentRepository;
import com.example.searchservice.api.web.dto.CreateDocumentRequest;
import com.example.searchservice.api.web.dto.PermissionRequest;
import com.example.searchservice.api.web.dto.UpdateDocumentRequest;
import com.example.searchservice.common.entity.Document;
import com.example.searchservice.common.entity.DocumentStatus;
import com.example.searchservice.common.entity.Permission;
import com.example.searchservice.common.event.ActionType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Slf4j
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final OutboxWriter outboxWriter;

    public DocumentService(DocumentRepository documentRepository, OutboxWriter outboxWriter) {
        this.documentRepository = documentRepository;
        this.outboxWriter = outboxWriter;
    }

    @Transactional
    public Document create(String tenantId, CreateDocumentRequest request) {
        Document document = Document.builder()
                .tenantId(tenantId)
                .title(request.title())
                .content(request.content())
                .tags(request.tags() == null ? List.of() : request.tags())
                .permissions(toPermissions(request.permissions()))
                .status(DocumentStatus.PENDING)
                .build();
        document = documentRepository.save(document);

        outboxWriter.write(document.getId(), tenantId, ActionType.CREATE);
        return document;
    }

    @Transactional(readOnly = true)
    public Document get(String tenantId, UUID id) {
        Document document = documentRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new DocumentNotFoundException(id));
        if (document.getStatus() == DocumentStatus.DELETED) {
            throw new DocumentNotFoundException(id);
        }
        return document;
    }

    /**
     * Partial update. Whether title/content changed decides the ActionType:
     * content changing means the embedding is now stale and must be
     * recomputed (CONTENT_UPDATED, indexer-worker does a full ES reindex);
     * a tags/permissions-only change doesn't touch the embedding at all
     * (METADATA_UPDATED, indexer-worker does a cheap partial ES update).
     * Getting this distinction right is the entire point of carrying
     * ActionType on the event instead of a single generic "changed".
     */
    @Transactional
    public Document update(String tenantId, UUID id, UpdateDocumentRequest request) {
        Document document = documentRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new DocumentNotFoundException(id));
        if (document.getStatus() == DocumentStatus.DELETED) {
            throw new DocumentNotFoundException(id);
        }

        boolean contentChanged = false;
        boolean metadataChanged = false;
        if (request.title() != null && !request.title().equals(document.getTitle())) {
            document.setTitle(request.title());
            contentChanged = true;
        }
        if (request.content() != null && !request.content().equals(document.getContent())) {
            document.setContent(request.content());
            contentChanged = true;
        }
        if (request.tags() != null) {
            document.setTags(request.tags());
            metadataChanged = true;
        }
        if (request.permissions() != null) {
            document.setPermissions(toPermissions(request.permissions()));
            metadataChanged = true;
        }
        if (!contentChanged && !metadataChanged) {
            return document;
        }

        document.setStatus(DocumentStatus.PENDING);
        document = documentRepository.save(document);

        outboxWriter.write(document.getId(), tenantId,
                contentChanged ? ActionType.CONTENT_UPDATED : ActionType.METADATA_UPDATED);
        return document;
    }

    @Transactional
    public void delete(String tenantId, UUID id) {
        Document document = documentRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new DocumentNotFoundException(id));

        document.setStatus(DocumentStatus.DELETED);
        documentRepository.save(document);

        outboxWriter.write(id, tenantId, ActionType.DELETE);
    }

    private List<Permission> toPermissions(List<PermissionRequest> requests) {
        if (requests == null) {
            return List.of();
        }
        return requests.stream()
                .map(r -> new Permission(r.principalId(), r.role()))
                .collect(Collectors.toList());
    }
}
