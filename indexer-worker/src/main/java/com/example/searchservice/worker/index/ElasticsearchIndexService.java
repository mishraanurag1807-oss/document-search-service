package com.example.searchservice.worker.index;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.example.searchservice.common.embedding.MockEmbeddingService;
import com.example.searchservice.worker.replica.DocumentSnapshot;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Indexing side of the single Elasticsearch index that now backs
 * keyword, semantic (native dense_vector/kNN), and hybrid search — Qdrant
 * was retired (see ARCHITECTURE.md). Mapping notes:
 *
 * - `permissions` is `nested`, not a plain object array: a plain array of
 *   {principalId, role} objects would let a query for
 *   principalId=A AND role=editor incorrectly match a document where A only
 *   has role=viewer and some other principal B has role=editor (ES flattens
 *   object-array fields, losing the association between a principalId and
 *   its own role). `nested` keeps each grant as its own indexed unit so
 *   that association is preserved — at the cost of nested queries being
 *   more expensive (ES stores nested objects as separate hidden Lucene
 *   documents joined at query time).
 * - `viewerPrincipalIds` is the deliberate cost workaround: a flat keyword
 *   array of every principalId with *any* grant, computed here at index
 *   time. The common query ("can principal X see this at all") hits this
 *   flat field with a cheap term filter instead of paying the nested-query
 *   cost; the nested query on `permissions` is reserved for the rarer,
 *   precise "does X specifically have role Y" query. See SearchFilters in
 *   search-api for the query-side half of this arrangement.
 */
@Service
@Slf4j
public class ElasticsearchIndexService {

    private final ElasticsearchClient client;
    private final String index;
    private final MockEmbeddingService embeddingService;
    private final int vectorSize;

    public ElasticsearchIndexService(ElasticsearchClient client,
                                      @Value("${app.elasticsearch.index}") String index,
                                      MockEmbeddingService embeddingService,
                                      @Value("${app.embedding.vector-size}") int vectorSize) {
        this.client = client;
        this.index = index;
        this.embeddingService = embeddingService;
        this.vectorSize = vectorSize;
    }

    @PostConstruct
    void ensureIndex() throws IOException {
        boolean exists = client.indices().exists(e -> e.index(index)).value();
        if (exists) {
            return;
        }
        String body = """
                {
                  "settings": {
                    "number_of_shards": 3,
                    "number_of_replicas": 1,
                    "analysis": {
                      "filter": {
                        "synonym_filter": {
                          "type": "synonym",
                          "synonyms": [
                            "revenue, income, earnings",
                            "churn, attrition",
                            "outage, incident, downtime"
                          ]
                        }
                      },
                      "analyzer": {
                        "content_synonyms": {
                          "type": "custom",
                          "tokenizer": "standard",
                          "filter": ["lowercase", "synonym_filter"]
                        }
                      }
                    }
                  },
                  "mappings": {
                    "properties": {
                      "tenantId": { "type": "keyword" },
                      "title": {
                        "type": "text",
                        "analyzer": "standard",
                        "fields": {
                          "autocomplete": { "type": "search_as_you_type" }
                        }
                      },
                      "content": {
                        "type": "text",
                        "analyzer": "content_synonyms"
                      },
                      "tags": { "type": "keyword" },
                      "viewerPrincipalIds": { "type": "keyword" },
                      "permissions": {
                        "type": "nested",
                        "properties": {
                          "principalId": { "type": "keyword" },
                          "role": { "type": "keyword" }
                        }
                      },
                      "embedding": {
                        "type": "dense_vector",
                        "dims": %d,
                        "index": true,
                        "similarity": "cosine"
                      },
                      "createdAt": { "type": "date" }
                    }
                  }
                }
                """.formatted(vectorSize);

        client.indices().create(c -> c.index(index).withJson(new StringReader(body)));
        log.info("Created Elasticsearch index '{}' (3 shards x 1 replica across the cluster, nested permissions, dense_vector embedding, typeahead, synonyms)", index);
    }

    /** Full index (replace): used for CREATE and CONTENT_UPDATED — recomputes the embedding. */
    public void indexDocument(DocumentSnapshot snapshot) throws IOException {
        float[] vector = embeddingService.embed(snapshot.title(), snapshot.content());
        List<Float> vectorList = new ArrayList<>(vector.length);
        for (float v : vector) {
            vectorList.add(v);
        }

        client.index(i -> i
                .index(index)
                .id(snapshot.id().toString())
                .document(Map.of(
                        "tenantId", snapshot.tenantId(),
                        "title", snapshot.title(),
                        "content", snapshot.content(),
                        "tags", snapshot.tags(),
                        "permissions", toPermissionMaps(snapshot),
                        "viewerPrincipalIds", viewerPrincipalIds(snapshot),
                        "embedding", vectorList
                ))
        );
    }

    /**
     * Partial update: used for METADATA_UPDATED — merges only
     * tags/permissions/viewerPrincipalIds into the existing ES document via
     * ES's `_update` (doc-merge) API. Deliberately does NOT touch title,
     * content, or embedding, so a tags-only edit never re-runs the
     * (comparatively expensive) embedding computation.
     */
    public void partialUpdate(DocumentSnapshot snapshot) throws IOException {
        client.update(u -> u
                        .index(index)
                        .id(snapshot.id().toString())
                        .doc(Map.of(
                                "tags", snapshot.tags(),
                                "permissions", toPermissionMaps(snapshot),
                                "viewerPrincipalIds", viewerPrincipalIds(snapshot)
                        )),
                Map.class
        );
    }

    public void deleteDocument(String documentId) throws IOException {
        client.delete(d -> d.index(index).id(documentId));
    }

    private List<Map<String, String>> toPermissionMaps(DocumentSnapshot snapshot) {
        List<Map<String, String>> permissions = new ArrayList<>();
        for (DocumentSnapshot.PermissionRecord p : snapshot.permissions()) {
            permissions.add(Map.of("principalId", p.principalId(), "role", p.role()));
        }
        return permissions;
    }

    private List<String> viewerPrincipalIds(DocumentSnapshot snapshot) {
        Set<String> ids = new LinkedHashSet<>();
        for (DocumentSnapshot.PermissionRecord p : snapshot.permissions()) {
            ids.add(p.principalId());
        }
        return new ArrayList<>(ids);
    }
}
