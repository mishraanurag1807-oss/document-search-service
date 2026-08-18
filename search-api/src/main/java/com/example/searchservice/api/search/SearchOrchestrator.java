package com.example.searchservice.api.search;

import com.example.searchservice.api.cache.SearchCacheService;
import com.example.searchservice.api.web.dto.FacetBucket;
import com.example.searchservice.api.web.dto.SearchResponse;
import com.example.searchservice.api.web.dto.SearchResultItem;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@Slf4j
public class SearchOrchestrator {

    private final ElasticsearchSearchService elasticsearchSearchService;
    private final QdrantSearchService qdrantSearchService;
    private final SearchCacheService cacheService;

    public SearchOrchestrator(ElasticsearchSearchService elasticsearchSearchService,
                               QdrantSearchService qdrantSearchService,
                               SearchCacheService cacheService) {
        this.elasticsearchSearchService = elasticsearchSearchService;
        this.qdrantSearchService = qdrantSearchService;
        this.cacheService = cacheService;
    }

    public SearchResponse search(String tenantId, String query, String mode, String tag, int page, int size) {
        String cacheKey = cacheService.buildKey(tenantId, mode, query, tag, page, size);
        var cached = cacheService.get(cacheKey);
        if (cached.isPresent()) {
            SearchResponse hit = cached.get();
            return new SearchResponse(hit.total(), hit.tookMs(), true, hit.mode(), hit.results(), hit.facets());
        }

        SearchResponse response = switch (mode) {
            case "semantic" -> semanticSearch(tenantId, query, page, size);
            case "hybrid" -> hybridSearch(tenantId, query, tag, page, size);
            default -> keywordSearch(tenantId, query, tag, page, size);
        };

        cacheService.put(cacheKey, response);
        return response;
    }

    private SearchResponse keywordSearch(String tenantId, String query, String tag, int page, int size) {
        long start = System.currentTimeMillis();
        try {
            ElasticsearchSearchService.Page result = elasticsearchSearchService.search(tenantId, query, tag, page, size);
            return new SearchResponse(result.total(), result.tookMs(), false, "keyword", result.items(), result.facets());
        } catch (Exception e) {
            log.error("Elasticsearch search failed: {}", e.getMessage());
            return new SearchResponse(0, System.currentTimeMillis() - start, false, "keyword", List.of(), Map.of());
        }
    }

    private SearchResponse semanticSearch(String tenantId, String query, int page, int size) {
        long start = System.currentTimeMillis();
        List<SearchResultItem> items = qdrantSearchService.search(tenantId, query, page, size);
        long took = System.currentTimeMillis() - start;
        // Qdrant payload filters could support facet counts too, but that's
        // out of scope for the mock-embedding prototype — facets are only
        // meaningful on the keyword/hybrid paths that touch Elasticsearch.
        return new SearchResponse(items.size(), took, false, "semantic", items, Map.of());
    }

    /**
     * Reciprocal rank fusion: each result's fused score is the sum of
     * 1/(60+rank) across the lists it appears in, a simple and robust way
     * to combine keyword and vector rankings without needing their raw
     * scores to be on the same scale.
     */
    private SearchResponse hybridSearch(String tenantId, String query, String tag, int page, int size) {
        long start = System.currentTimeMillis();
        List<SearchResultItem> keywordResults;
        Map<String, List<FacetBucket>> facets = Map.of();
        try {
            ElasticsearchSearchService.Page keywordPage = elasticsearchSearchService.search(tenantId, query, tag, page, size);
            keywordResults = keywordPage.items();
            facets = keywordPage.facets();
        } catch (Exception e) {
            log.error("Elasticsearch leg of hybrid search failed: {}", e.getMessage());
            keywordResults = List.of();
        }
        List<SearchResultItem> semanticResults = qdrantSearchService.search(tenantId, query, page, size);

        Map<String, Double> fusedScore = new LinkedHashMap<>();
        Map<String, SearchResultItem> byId = new LinkedHashMap<>();
        rankAndFuse(keywordResults, fusedScore, byId);
        rankAndFuse(semanticResults, fusedScore, byId);

        List<SearchResultItem> fused = new ArrayList<>();
        fusedScore.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(size)
                .forEach(e -> {
                    SearchResultItem base = byId.get(e.getKey());
                    fused.add(new SearchResultItem(base.id(), base.title(), base.highlights(), e.getValue()));
                });

        long took = System.currentTimeMillis() - start;
        return new SearchResponse(fused.size(), took, false, "hybrid", fused, facets);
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
