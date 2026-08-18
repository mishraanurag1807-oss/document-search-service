package com.example.searchservice.worker.index;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.example.searchservice.common.event.DocumentIndexEvent;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.Map;

@Service
@Slf4j
public class ElasticsearchIndexService {

    private final ElasticsearchClient client;
    private final String index;

    public ElasticsearchIndexService(ElasticsearchClient client, @Value("${app.elasticsearch.index}") String index) {
        this.client = client;
        this.index = index;
    }

    @PostConstruct
    void ensureIndex() throws IOException {
        boolean exists = client.indices().exists(e -> e.index(index)).value();
        if (exists) {
            return;
        }
        client.indices().create(c -> c
                .index(index)
                .mappings(m -> m
                        .properties("tenantId", p -> p.keyword(k -> k))
                        .properties("title", p -> p.text(t -> t.analyzer("standard")))
                        .properties("content", p -> p.text(t -> t.analyzer("standard")))
                        .properties("tags", p -> p.keyword(k -> k))
                        .properties("createdAt", p -> p.date(d -> d))
                )
        );
        log.info("Created Elasticsearch index '{}'", index);
    }

    public void indexDocument(DocumentIndexEvent event) throws IOException {
        client.index(i -> i
                .index(index)
                .id(event.getDocumentId().toString())
                .document(Map.of(
                        "tenantId", event.getTenantId(),
                        "title", event.getTitle(),
                        "content", event.getContent(),
                        "tags", event.getTags() == null ? java.util.List.of() : event.getTags(),
                        "createdAt", event.getOccurredAt().toString()
                ))
        );
    }

    public void deleteDocument(String documentId) throws IOException {
        client.delete(d -> d.index(index).id(documentId));
    }
}
