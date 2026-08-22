package com.example.searchservice.worker.kafka;

import com.example.searchservice.common.entity.DocumentStatus;
import com.example.searchservice.common.event.DocumentIndexEvent;
import com.example.searchservice.worker.index.ElasticsearchIndexService;
import com.example.searchservice.worker.replica.DocumentSnapshot;
import com.example.searchservice.worker.replica.ReplicaDocumentReader;
import com.example.searchservice.worker.repository.DocumentRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Thin-event consumer: the event says *what* changed (id + why), this
 * fetches *current* state from the read replica and reflects that into
 * Elasticsearch — never trusting stale content the event might otherwise
 * have carried. See DocumentIndexEvent's Javadoc for why.
 */
@Component
@Slf4j
public class DocumentEventConsumer {

    private final ElasticsearchIndexService elasticsearchIndexService;
    private final ReplicaDocumentReader replicaDocumentReader;
    private final DocumentRepository documentRepository;

    public DocumentEventConsumer(ElasticsearchIndexService elasticsearchIndexService,
                                  ReplicaDocumentReader replicaDocumentReader,
                                  DocumentRepository documentRepository) {
        this.elasticsearchIndexService = elasticsearchIndexService;
        this.replicaDocumentReader = replicaDocumentReader;
        this.documentRepository = documentRepository;
    }

    @KafkaListener(topics = "${app.kafka.topic}", containerFactory = "kafkaListenerContainerFactory")
    public void onEvent(DocumentIndexEvent event) {
        process(event);
    }

    /**
     * Same processing logic as onEvent, but wired to a separate topic,
     * consumer group, and (deliberately capped) concurrency — see
     * KafkaConsumerConfig#bootstrapListenerContainerFactory. This is what a
     * bootstrap reindex actually flows through, never document-events, so a
     * tenant-wide replay can't add lag to real-time writes.
     */
    @KafkaListener(topics = "${app.kafka.bootstrap-topic}", containerFactory = "bootstrapListenerContainerFactory")
    public void onBootstrapEvent(DocumentIndexEvent event) {
        process(event);
    }

    private void process(DocumentIndexEvent event) {
        log.info("Consuming {} for document {} (tenant {})", event.getActionType(), event.getDocumentId(), event.getTenantId());
        try {
            switch (event.getActionType()) {
                case DELETE -> handleDelete(event);
                case CREATE, CONTENT_UPDATED -> handleFullIndex(event);
                case METADATA_UPDATED -> handlePartialUpdate(event);
            }
        } catch (Exception e) {
            // Let the listener container's error handler retry with backoff and,
            // after exhausting retries, publish to the DLT (see KafkaConsumerConfig).
            log.error("Failed to process {} for document {}: {}", event.getActionType(), event.getDocumentId(), e.getMessage());
            throw new RuntimeException("Indexing failed for document " + event.getDocumentId(), e);
        }
    }

    private void handleFullIndex(DocumentIndexEvent event) throws Exception {
        DocumentSnapshot snapshot = fetchSnapshot(event);
        // A soft-deleted document can still legitimately reach this path —
        // e.g. the bootstrap/backfill endpoint (BootstrapService) queues
        // CONTENT_UPDATED for every document in a tenant/time window
        // regardless of status, since its job is "make the index match
        // Postgres," not "only touch non-deleted rows." Without this check
        // a bootstrap replay would resurrect a deleted document into
        // search results by indexing it as if it were live.
        if ("DELETED".equals(snapshot.status())) {
            elasticsearchIndexService.deleteDocument(snapshot.id().toString());
            return;
        }
        elasticsearchIndexService.indexDocument(snapshot);
        updateStatus(event.getDocumentId().toString(), DocumentStatus.INDEXED);
    }

    private void handlePartialUpdate(DocumentIndexEvent event) throws Exception {
        DocumentSnapshot snapshot = fetchSnapshot(event);
        if ("DELETED".equals(snapshot.status())) {
            elasticsearchIndexService.deleteDocument(snapshot.id().toString());
            return;
        }
        elasticsearchIndexService.partialUpdate(snapshot);
        updateStatus(event.getDocumentId().toString(), DocumentStatus.INDEXED);
    }

    private DocumentSnapshot fetchSnapshot(DocumentIndexEvent event) {
        // Read-your-own-write-ish safety net: the replica can lag behind
        // the primary by a few milliseconds, so an event processed
        // immediately after the write could momentarily find nothing here.
        // Retrying inside the same poll (rather than immediately failing to
        // the DLT after 3 broker-level retries) absorbs that ordinary,
        // expected replication lag instead of treating it as a poison
        // message.
        for (int attempt = 1; attempt <= 5; attempt++) {
            Optional<DocumentSnapshot> snapshot = replicaDocumentReader.findById(event.getDocumentId());
            if (snapshot.isPresent()) {
                return snapshot.get();
            }
            sleep(100L * attempt);
        }
        throw new IllegalStateException("Document " + event.getDocumentId() + " not visible on replica after retries");
    }

    private void handleDelete(DocumentIndexEvent event) {
        try {
            elasticsearchIndexService.deleteDocument(event.getDocumentId().toString());
        } catch (Exception e) {
            log.warn("ES delete failed (may already be absent) for {}: {}", event.getDocumentId(), e.getMessage());
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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
     * Listens to both dead-letter topics (live and bootstrap) so a document
     * that permanently fails to index is marked FAILED in Postgres instead
     * of silently staying PENDING forever, regardless of which path it came
     * through.
     */
    @KafkaListener(topics = {"${app.kafka.topic}.DLT", "${app.kafka.bootstrap-topic}.DLT"},
            containerFactory = "dltListenerContainerFactory")
    public void onDeadLetter(org.apache.kafka.clients.consumer.ConsumerRecord<String, Object> record) {
        if (record.value() instanceof DocumentIndexEvent event) {
            log.error("Document {} moved to DLT after exhausting retries, marking FAILED", event.getDocumentId());
            updateStatus(event.getDocumentId().toString(), DocumentStatus.FAILED);
        } else if (record.value() instanceof java.util.Map<?, ?> map && map.get("documentId") != null) {
            updateStatus(map.get("documentId").toString(), DocumentStatus.FAILED);
        }
    }
}
