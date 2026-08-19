package com.example.searchservice.api.search;

import com.example.searchservice.api.cache.SearchCacheService;
import com.example.searchservice.api.web.dto.SearchResponse;
import com.example.searchservice.api.web.dto.SearchResultItem;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

@Service
@Slf4j
public class SearchOrchestrator {

    private final ElasticsearchSearchService elasticsearchSearchService;
    private final SearchCacheService cacheService;
    private final ExecutorService searchExecutor;

    public SearchOrchestrator(ElasticsearchSearchService elasticsearchSearchService,
                               SearchCacheService cacheService,
                               ExecutorService searchExecutor) {
        this.elasticsearchSearchService = elasticsearchSearchService;
        this.cacheService = cacheService;
        this.searchExecutor = searchExecutor;
    }

    public SearchResponse search(String tenantId, String query, String mode, SearchFilters filters, int page, int size) {
        String cacheKey = cacheService.buildKey(tenantId, mode, query, filters, page, size);
        var cached = cacheService.get(cacheKey);
        if (cached.isPresent()) {
            SearchResponse hit = cached.get();
            return new SearchResponse(hit.total(), hit.tookMs(), true, hit.mode(), hit.results(), hit.facets());
        }

        SearchResponse response = switch (mode) {
            case "semantic" -> semanticSearch(tenantId, query, filters, page, size);
            case "hybrid" -> hybridSearch(tenantId, query, filters, page, size);
            default -> keywordSearch(tenantId, query, filters, page, size);
        };

        cacheService.put(cacheKey, response);
        return response;
    }

    private SearchResponse keywordSearch(String tenantId, String query, SearchFilters filters, int page, int size) {
        long start = System.currentTimeMillis();
        try {
            ElasticsearchSearchService.Page result = elasticsearchSearchService.search(tenantId, query, filters, page, size);
            return new SearchResponse(result.total(), result.tookMs(), false, "keyword", result.items(), result.facets());
        } catch (BulkheadFullException | CallNotPermittedException overload) {
            // Deliberately NOT caught-and-degraded like the branch below:
            // an empty result set with HTTP 200 would be indistinguishable
            // from "genuinely no matches" to the caller, hiding the fact
            // that the system is overloaded rather than that the query
            // failed to match anything. Let it propagate to
            // GlobalExceptionHandler, which maps both to a 503 the caller
            // can actually act on (back off and retry).
            throw overload;
        } catch (Exception e) {
            log.error("Elasticsearch keyword search failed: {}", e.getMessage());
            return new SearchResponse(0, System.currentTimeMillis() - start, false, "keyword", List.of(), Map.of());
        }
    }

    private SearchResponse semanticSearch(String tenantId, String query, SearchFilters filters, int page, int size) {
        long start = System.currentTimeMillis();
        try {
            ElasticsearchSearchService.Page result = elasticsearchSearchService.knnSearch(tenantId, query, filters, page, size);
            return new SearchResponse(result.total(), result.tookMs(), false, "semantic", result.items(), Map.of());
        } catch (BulkheadFullException | CallNotPermittedException overload) {
            throw overload; // see keywordSearch's comment on this branch
        } catch (Exception e) {
            log.error("Elasticsearch kNN search failed: {}", e.getMessage());
            return new SearchResponse(0, System.currentTimeMillis() - start, false, "semantic", List.of(), Map.of());
        }
    }

    /**
     * Reciprocal rank fusion: each result's fused score is the sum of
     * 1/(60+rank) across the lists it appears in, a simple and robust way
     * to combine keyword and vector rankings without needing their raw
     * scores to be on the same scale. The two legs are independent
     * Elasticsearch calls (BM25 and kNN can't be mixed into a single
     * `query`+`knn` request and still control fusion ourselves), so they're
     * fired concurrently — hybrid latency is max(keyword, semantic), not
     * their sum.
     */
    private SearchResponse hybridSearch(String tenantId, String query, SearchFilters filters, int page, int size) {
        long start = System.currentTimeMillis();

        CompletableFuture<ElasticsearchSearchService.Page> keywordFuture = CompletableFuture.supplyAsync(
                () -> safeSearch(tenantId, query, filters, page, size), searchExecutor);
        CompletableFuture<ElasticsearchSearchService.Page> semanticFuture = CompletableFuture.supplyAsync(
                () -> safeKnn(tenantId, query, filters, page, size), searchExecutor);

        ElasticsearchSearchService.Page keywordPage = keywordFuture.join();
        ElasticsearchSearchService.Page semanticPage = semanticFuture.join();

        Map<String, Double> fusedScore = new LinkedHashMap<>();
        Map<String, SearchResultItem> byId = new LinkedHashMap<>();
        rankAndFuse(keywordPage.items(), fusedScore, byId);
        rankAndFuse(semanticPage.items(), fusedScore, byId);

        List<SearchResultItem> fused = new ArrayList<>();
        fusedScore.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(size)
                .forEach(e -> {
                    SearchResultItem base = byId.get(e.getKey());
                    fused.add(new SearchResultItem(base.id(), base.title(), base.highlights(), e.getValue()));
                });

        long took = System.currentTimeMillis() - start;
        return new SearchResponse(fused.size(), took, false, "hybrid", fused, keywordPage.facets());
    }

    // Unlike keywordSearch/semanticSearch above, hybrid's per-leg helpers
    // deliberately swallow every exception, including overload signals: a
    // hybrid request should still return the best-effort results from
    // whichever leg succeeded rather than fail the whole request because
    // one leg was overloaded or briefly unavailable — a different,
    // intentional trade-off for a combinator that already tolerates a
    // degraded leg by design (see rankAndFuse).
    private ElasticsearchSearchService.Page safeSearch(String tenantId, String query, SearchFilters filters, int page, int size) {
        try {
            return elasticsearchSearchService.search(tenantId, query, filters, page, size);
        } catch (Exception e) {
            log.error("Elasticsearch leg of hybrid search failed: {}", e.getMessage());
            return new ElasticsearchSearchService.Page(0, 0, List.of(), Map.of());
        }
    }

    private ElasticsearchSearchService.Page safeKnn(String tenantId, String query, SearchFilters filters, int page, int size) {
        try {
            return elasticsearchSearchService.knnSearch(tenantId, query, filters, page, size);
        } catch (Exception e) {
            log.error("kNN leg of hybrid search failed: {}", e.getMessage());
            return new ElasticsearchSearchService.Page(0, 0, List.of(), Map.of());
        }
    }

    private void rankAndFuse(List<SearchResultItem> results, Map<String, Double> fusedScore, Map<String, SearchResultItem> byId) {
        int rank = 1;
        for (SearchResultItem item : results) {
            String key = item.id().toString();
            fusedScore.merge(key, 1.0 / (60 + rank), Double::sum);
            byId.putIfAbsent(key, item);
            rank++;
        }
    }
}
