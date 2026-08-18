package com.example.searchservice.api.web;

import com.example.searchservice.api.service.DocumentService;
import com.example.searchservice.api.web.dto.CreateDocumentRequest;
import com.example.searchservice.api.web.dto.CreateDocumentResponse;
import com.example.searchservice.api.web.dto.DocumentResponse;
import com.example.searchservice.api.web.dto.UpdateDocumentRequest;
import com.example.searchservice.common.entity.Document;
import com.example.searchservice.common.tenant.TenantContext;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/documents")
public class DocumentController {

    private final DocumentService documentService;

    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @PostMapping
    public ResponseEntity<CreateDocumentResponse> create(@Valid @RequestBody CreateDocumentRequest request) {
        Document document = documentService.create(TenantContext.get(), request);
        return ResponseEntity
                .status(HttpStatus.ACCEPTED)
                .location(URI.create("/documents/" + document.getId()))
                .body(new CreateDocumentResponse(document.getId(), document.getStatus()));
    }

    @GetMapping("/{id}")
    public DocumentResponse get(@PathVariable("id") UUID id) {
        return DocumentResponse.from(documentService.get(TenantContext.get(), id));
    }

    @PatchMapping("/{id}")
    public DocumentResponse update(@PathVariable("id") UUID id, @RequestBody UpdateDocumentRequest request) {
        return DocumentResponse.from(documentService.update(TenantContext.get(), id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") UUID id) {
        documentService.delete(TenantContext.get(), id);
        return ResponseEntity.noContent().build();
    }
}
