package com.example.searchservice.api.search;

import com.example.searchservice.api.web.dto.SearchResultItem;
import com.example.searchservice.common.embedding.MockEmbeddingService;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Semantic search over Qdrant (mode=semantic). Uses the same
 * MockEmbeddingService as indexer-worker so query and document vectors are
 * produced identically; see that class's Javadoc for the "not real
 * semantics" caveat this feature ships with in prototype form.
 */
@Service
public class QdrantSearchService {

    private final RestClient qdrantRestClient;
    private final MockEmbeddingService embeddingService;
    private final String collection;

    public QdrantSearchService(RestClient qdrantRestClient,
                                MockEmbeddingService embeddingService,
                                @Value("${app.qdrant.collection}") String collection) {
        this.qdrantRestClient = qdrantRestClient;
        this.embeddingService = embeddingService;
        this.collection = collection;
    }

    @SuppressWarnings("unchecked")
    @CircuitBreaker(name = "qdrant")
    @Retry(name = "qdrant")
    public List<SearchResultItem> search(String tenantId, String query, int page, int size) {
        float[] vector = embeddingService.embed(query, "");
        List<Float> vectorList = new ArrayList<>(vector.length);
        for (float v : vector) {
            vectorList.add(v);
        }

        Map<String, Object> body = Map.of(
                "vector", vectorList,
                "limit", size,
                "offset", page * size,
                "with_payload", true,
                "filter", Map.of("must", List.of(
                        Map.of("key", "tenantId", "match", Map.of("value", tenantId))
                ))
        );

        Map<String, Object> response = qdrantRestClient.post()
                .uri("/collections/{name}/points/search", collection)
                .body(body)
                .retrieve()
                .body(Map.class);

        List<SearchResultItem> items = new ArrayList<>();
        if (response == null || response.get("result") == null) {
            return items;
        }
        for (Object raw : (List<Object>) response.get("result")) {
            Map<String, Object> point = (Map<String, Object>) raw;
            Map<String, Object> payload = (Map<String, Object>) point.get("payload");
            double score = point.get("score") instanceof Number n ? n.doubleValue() : 0.0;
            items.add(new SearchResultItem(
                    UUID.fromString(String.valueOf(point.get("id"))),
                    payload != null ? String.valueOf(payload.get("title")) : "",
                    List.of(),
                    score
            ));
        }
        return items;
    }
}
