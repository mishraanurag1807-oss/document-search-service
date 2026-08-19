package com.example.searchservice.api.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.example.searchservice.api.web.dto.FacetBucket;
import com.example.searchservice.api.web.dto.SearchResultItem;
import com.example.searchservice.common.embedding.MockEmbeddingService;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * All search modes (keyword/semantic/hybrid) hit this one Elasticsearch
 * index now — semantic search used to be a separate Qdrant call, but ES
 * 8.x's native dense_vector + kNN support made a second vector-only system
 * an unjustified cost for this system's actual needs (two systems to
 * operate, and the original hybrid-mode implementation literally called
 * both sequentially, meaning hybrid latency was keyword_latency +
 * semantic_latency instead of max(keyword_latency, semantic_latency)). See
 * ARCHITECTURE.md for the full trade-off writeup.
 */
@Service
public class ElasticsearchSearchService {

    private static final String TAGS_AGG_NAME = "tags";
    private static final String EMBEDDING_FIELD = "embedding";
    private static final String VIEWER_PRINCIPAL_IDS_FIELD = "viewerPrincipalIds";
    private static final String PERMISSIONS_PATH = "permissions";

    private final ElasticsearchClient client;
    private final String index;
    private final MockEmbeddingService embeddingService;

    public ElasticsearchSearchService(ElasticsearchClient client,
                                       @Value("${app.elasticsearch.index}") String index,
                                       MockEmbeddingService embeddingService) {
        this.client = client;
        this.index = index;
        this.embeddingService = embeddingService;
    }

    public record Page(long total, long tookMs, List<SearchResultItem> items, Map<String, List<FacetBucket>> facets) {
    }

    // Bulkhead caps how many Tomcat request threads can simultaneously be
    // blocked inside an Elasticsearch call. Without this, a slow/overloaded
    // ES cluster can eventually consume the entire shared servlet thread
    // pool with threads waiting on it, starving requests that don't even
    // touch ES (e.g. GET /documents/{id}, which only reads Postgres) —
    // circuit breakers alone don't prevent that, since they only react
    // after a failure-rate threshold trips, not to concurrency itself.
    @Bulkhead(name = "elasticsearch")
    @CircuitBreaker(name = "elasticsearch")
    @Retry(name = "elasticsearch")
    public Page search(String tenantId, String query, SearchFilters filters, int page, int size) throws IOException {
        SearchResponse<Map> response = client.search(s -> s
                        .index(index)
                        .from(page * size)
                        .size(size)
                        .query(q -> q.bool(b -> {
                            applyCommonFilters(b, tenantId, filters);
                            b.must(m -> m.multiMatch(mm -> mm
                                    .query(query)
                                    .fields("title^2", "content")
                                    .fuzziness("AUTO")
                            ));
                            return b;
                        }))
                        .highlight(h -> h
                                .fields("title", f -> f)
                                .fields("content", f -> f.fragmentSize(150).numberOfFragments(2))
                        )
                        .aggregations(TAGS_AGG_NAME, a -> a.terms(t -> t.field("tags").size(20))),
                Map.class
        );
        return toPage(response, true);
    }

    /**
     * Pure kNN search (no BM25 leg) — mode=semantic. Filters are applied
     * inside the knn clause itself (ES's native pre-filtering), not as a
     * post-filter, so tenant isolation holds even though this bypasses the
     * bool/multi_match query entirely.
     */
    @Bulkhead(name = "elasticsearch")
    @CircuitBreaker(name = "elasticsearch")
    @Retry(name = "elasticsearch")
    public Page knnSearch(String tenantId, String queryText, SearchFilters filters, int page, int size) throws IOException {
        float[] vector = embeddingService.embed(queryText, "");
        List<Float> vectorList = new ArrayList<>(vector.length);
        for (float v : vector) {
            vectorList.add(v);
        }
        int k = page * size + size;

        SearchResponse<Map> response = client.search(s -> s
                        .index(index)
                        .knn(knn -> knn
                                .field(EMBEDDING_FIELD)
                                .queryVector(vectorList)
                                .k(k)
                                .numCandidates(Math.max(k * 10, 50))
                                .filter(f -> f.bool(b -> {
                                    applyCommonFilters(b, tenantId, filters);
                                    return b;
                                }))
                        )
                        .from(page * size)
                        .size(size),
                Map.class
        );
        return toPage(response, false);
    }

    private void applyCommonFilters(BoolQuery.Builder b, String tenantId, SearchFilters filters) {
        b.filter(f -> f.term(t -> t.field("tenantId").value(tenantId)));
        if (filters.tag() != null && !filters.tag().isBlank()) {
            b.filter(f -> f.term(t -> t.field("tags").value(filters.tag())));
        }
        if (filters.visibleTo() != null && !filters.visibleTo().isBlank()) {
            b.filter(f -> f.term(t -> t.field(VIEWER_PRINCIPAL_IDS_FIELD).value(filters.visibleTo())));
        }
        if (filters.hasNestedPermissionFilter()) {
            b.filter(f -> f.nested(n -> n
                    .path(PERMISSIONS_PATH)
                    .query(nq -> nq.bool(nb -> nb
                            .must(m1 -> m1.term(t -> t.field("permissions.principalId").value(filters.principalId())))
                            .must(m2 -> m2.term(t -> t.field("permissions.role").value(filters.role())))
                    ))
            ));
        }
    }

    private Page toPage(SearchResponse<Map> response, boolean includeFacets) {
        List<SearchResultItem> items = new ArrayList<>();
        for (Hit<Map> hit : response.hits().hits()) {
            Map<String, Object> source = hit.source();
            List<String> highlights = new ArrayList<>();
            if (hit.highlight() != null) {
                hit.highlight().values().forEach(highlights::addAll);
            }
            items.add(new SearchResultItem(
                    UUID.fromString(hit.id()),
                    source != null ? String.valueOf(source.get("title")) : "",
                    highlights,
                    hit.score() != null ? hit.score() : 0.0
            ));
        }

        Map<String, List<FacetBucket>> facets = Map.of();
        if (includeFacets) {
            var aggs = response.aggregations();
            if (aggs != null && aggs.containsKey(TAGS_AGG_NAME)) {
                List<FacetBucket> buckets = new ArrayList<>();
                aggs.get(TAGS_AGG_NAME).sterms().buckets().array().forEach(bucket ->
                        buckets.add(new FacetBucket(bucket.key().stringValue(), bucket.docCount())));
                facets = Map.of(TAGS_AGG_NAME, buckets);
            }
        }

        long total = response.hits().total() != null ? response.hits().total().value() : items.size();
        return new Page(total, response.took(), items, facets);
    }
}
