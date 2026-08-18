package com.example.searchservice.api.service;

import com.example.searchservice.api.exception.DocumentNotFoundException;
import com.example.searchservice.api.repository.DocumentRepository;
import com.example.searchservice.api.web.dto.CreateDocumentRequest;
import com.example.searchservice.common.entity.Document;
import com.example.searchservice.common.entity.DocumentStatus;
import com.example.searchservice.common.event.DocumentIndexEvent;
import com.example.searchservice.common.event.EventType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@Slf4j
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final DocumentEventPublisher eventPublisher;

    public DocumentService(DocumentRepository documentRepository, DocumentEventPublisher eventPublisher) {
        this.documentRepository = documentRepository;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public Document create(String tenantId, CreateDocumentRequest request) {
        List<String> tags = request.tags() == null ? List.of() : request.tags();
        Document document = Document.builder()
                .tenantId(tenantId)
                .title(request.title())
                .content(request.content())
                .tags(tags)
                .status(DocumentStatus.PENDING)
                .build();
        document = documentRepository.save(document);

        eventPublisher.publish(DocumentIndexEvent.builder()
                .eventType(EventType.DOCUMENT_CREATED)
                .documentId(document.getId())
                .tenantId(tenantId)
                .title(document.getTitle())
                .content(document.getContent())
                .tags(tags)
                .occurredAt(Instant.now())
                .build());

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

    @Transactional
    public void delete(String tenantId, UUID id) {
        Document document = documentRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new DocumentNotFoundException(id));

        document.setStatus(DocumentStatus.DELETED);
        documentRepository.save(document);

        eventPublisher.publish(DocumentIndexEvent.builder()
                .eventType(EventType.DOCUMENT_DELETED)
                .documentId(id)
                .tenantId(tenantId)
                .occurredAt(Instant.now())
                .build());
    }
}
