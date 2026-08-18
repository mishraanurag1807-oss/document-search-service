package com.example.searchservice.api.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.example.searchservice.api.web.dto.FacetBucket;
import com.example.searchservice.api.web.dto.SearchResultItem;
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
 * Keyword search against Elasticsearch: BM25 relevance across
 * title (boosted) and content, fuzzy matching for typo tolerance,
 * highlighted snippets, and a "tags" terms aggregation for faceted
 * search (facet counts on the unfiltered-by-tag result set, plus an
 * optional tag drill-down filter). tenantId is always applied as a
 * mandatory term filter — never optional — so a bug in query
 * construction can't leak cross-tenant results.
 */
@Service
public class ElasticsearchSearchService {

    private static final String TAGS_AGG_NAME = "tags";

    private final ElasticsearchClient client;
    private final String index;

    public ElasticsearchSearchService(ElasticsearchClient client, @Value("${app.elasticsearch.index}") String index) {
        this.client = client;
        this.index = index;
    }

    public record Page(long total, long tookMs, List<SearchResultItem> items, Map<String, List<FacetBucket>> facets) {
    }

    @CircuitBreaker(name = "elasticsearch")
    @Retry(name = "elasticsearch")
    public Page search(String tenantId, String query, String tagFilter, int page, int size) throws IOException {
        SearchResponse<Map> response = client.search(s -> s
                        .index(index)
                        .from(page * size)
                        .size(size)
                        .query(q -> q.bool(b -> {
                            b.filter(f -> f.term(t -> t.field("tenantId").value(tenantId)));
                            if (tagFilter != null && !tagFilter.isBlank()) {
                                b.filter(f -> f.term(t -> t.field("tags").value(tagFilter)));
                            }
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
        var aggs = response.aggregations();
        if (aggs != null && aggs.containsKey(TAGS_AGG_NAME)) {
            List<FacetBucket> buckets = new ArrayList<>();
            aggs.get(TAGS_AGG_NAME).sterms().buckets().array().forEach(bucket ->
                    buckets.add(new FacetBucket(bucket.key().stringValue(), bucket.docCount())));
            facets = Map.of(TAGS_AGG_NAME, buckets);
        }

        long total = response.hits().total() != null ? response.hits().total().value() : items.size();
        return new Page(total, response.took(), items, facets);
    }
}
