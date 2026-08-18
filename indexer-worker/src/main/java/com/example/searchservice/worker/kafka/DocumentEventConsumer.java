package com.example.searchservice.worker.kafka;

import com.example.searchservice.common.entity.Document;
import com.example.searchservice.common.entity.DocumentStatus;
import com.example.searchservice.common.event.DocumentIndexEvent;
import com.example.searchservice.worker.index.ElasticsearchIndexService;
import com.example.searchservice.worker.index.QdrantIndexService;
import com.example.searchservice.worker.repository.DocumentRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Slf4j
public class DocumentEventConsumer {

    private final ElasticsearchIndexService elasticsearchIndexService;
    private final QdrantIndexService qdrantIndexService;
    private final DocumentRepository documentRepository;

    public DocumentEventConsumer(ElasticsearchIndexService elasticsearchIndexService,
                                  QdrantIndexService qdrantIndexService,
                                  DocumentRepository documentRepository) {
        this.elasticsearchIndexService = elasticsearchIndexService;
        this.qdrantIndexService = qdrantIndexService;
        this.documentRepository = documentRepository;
    }

    @KafkaListener(topics = "${app.kafka.topic}", containerFactory = "kafkaListenerContainerFactory")
    public void onEvent(DocumentIndexEvent event) {
        log.info("Consuming {} for document {} (tenant {})", event.getEventType(), event.getDocumentId(), event.getTenantId());
        switch (event.getEventType()) {
            case DOCUMENT_CREATED -> handleCreated(event);
            case DOCUMENT_DELETED -> handleDeleted(event);
        }
    }

    private void handleCreated(DocumentIndexEvent event) {
        try {
            elasticsearchIndexService.indexDocument(event);
            qdrantIndexService.upsert(event);
            updateStatus(event.getDocumentId().toString(), DocumentStatus.INDEXED);
        } catch (Exception e) {
            // Let the listener container's error handler retry with backoff and,
            // after exhausting retries, publish to the DLT (see KafkaConsumerConfig).
            log.error("Failed to index document {}: {}", event.getDocumentId(), e.getMessage());
            throw new RuntimeException("Indexing failed for document " + event.getDocumentId(), e);
        }
    }

    private void handleDeleted(DocumentIndexEvent event) {
        try {
            elasticsearchIndexService.deleteDocument(event.getDocumentId().toString());
        } catch (Exception e) {
            log.warn("ES delete failed (may already be absent) for {}: {}", event.getDocumentId(), e.getMessage());
        }
        try {
            qdrantIndexService.delete(event.getDocumentId().toString());
        } catch (Exception e) {
            log.warn("Qdrant delete failed (may already be absent) for {}: {}", event.getDocumentId(), e.getMessage());
        }
    }

    @Transactional
    void updateStatus(String documentId, DocumentStatus status) {
        documentRepository.findById(java.util.UUID.fromString(documentId))
                .ifPresent(doc -> {
                    doc.setStatus(status);
                    documentRepository.save(doc);
                });
    }

    /**
     * Listens to the dead-letter topic so a document that permanently fails
     * to index is marked FAILED in Postgres instead of silently staying
     * PENDING forever.
     */
    @KafkaListener(topics = "${app.kafka.topic}.DLT", containerFactory = "kafkaListenerContainerFactory")
    public void onDeadLetter(org.apache.kafka.clients.consumer.ConsumerRecord<String, Object> record) {
        if (record.value() instanceof DocumentIndexEvent event) {
            log.error("Document {} moved to DLT after exhausting retries, marking FAILED", event.getDocumentId());
            updateStatus(event.getDocumentId().toString(), DocumentStatus.FAILED);
        } else if (record.value() instanceof java.util.Map<?, ?> map && map.get("documentId") != null) {
            updateStatus(map.get("documentId").toString(), DocumentStatus.FAILED);
        }
    }
}
