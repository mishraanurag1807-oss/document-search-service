package com.example.searchservice.worker.index;

import com.example.searchservice.common.embedding.MockEmbeddingService;
import com.example.searchservice.common.event.DocumentIndexEvent;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Upserts a (mocked) embedding per document into Qdrant, payload-tagged
 * with tenantId so semantic search in search-api can filter by tenant the
 * same way the Elasticsearch path does.
 */
@Service
@Slf4j
public class QdrantIndexService {

    private final RestClient qdrantRestClient;
    private final MockEmbeddingService embeddingService;
    private final String collection;
    private final int vectorSize;

    public QdrantIndexService(RestClient qdrantRestClient,
                               MockEmbeddingService embeddingService,
                               @Value("${app.qdrant.collection}") String collection,
                               @Value("${app.qdrant.vector-size}") int vectorSize) {
        this.qdrantRestClient = qdrantRestClient;
        this.embeddingService = embeddingService;
        this.collection = collection;
        this.vectorSize = vectorSize;
    }

    @PostConstruct
    void ensureCollection() {
        try {
            qdrantRestClient.put()
                    .uri("/collections/{name}", collection)
                    .body(Map.of("vectors", Map.of("size", vectorSize, "distance", "Cosine")))
                    .retrieve()
                    .toBodilessEntity();
            log.info("Ensured Qdrant collection '{}'", collection);
        } catch (Exception e) {
            log.warn("Could not ensure Qdrant collection '{}' yet: {}", collection, e.getMessage());
        }
    }

    public void upsert(DocumentIndexEvent event) {
        float[] vector = embeddingService.embed(event.getTitle(), event.getContent());
        List<Float> vectorList = new java.util.ArrayList<>(vector.length);
        for (float v : vector) {
            vectorList.add(v);
        }

        Map<String, Object> point = Map.of(
                "id", event.getDocumentId().toString(),
                "vector", vectorList,
                "payload", Map.of("tenantId", event.getTenantId(), "title", event.getTitle())
        );

        qdrantRestClient.put()
                .uri("/collections/{name}/points?wait=true", collection)
                .body(Map.of("points", List.of(point)))
                .retrieve()
                .toBodilessEntity();
    }

    public void delete(String documentId) {
        qdrantRestClient.post()
                .uri("/collections/{name}/points/delete?wait=true", collection)
                .body(Map.of("points", List.of(documentId)))
                .retrieve()
                .toBodilessEntity();
    }
}
