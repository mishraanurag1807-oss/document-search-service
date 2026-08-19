package com.example.searchservice.api.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;

/**
 * Configured with every node in the cluster (see app.elasticsearch.hosts /
 * docker-compose.yml's 3-node elasticsearch-1/2/3), not just one — the
 * underlying Apache HttpClient the ES Java client uses round-robins across
 * all configured hosts and fails over automatically if one is unreachable,
 * so this is real client-side load balancing/failover, not just a list for
 * show.
 */
@Configuration
public class ElasticsearchConfig {

    @Bean(destroyMethod = "close")
    public RestClient elasticsearchRestClient(@Value("${app.elasticsearch.hosts}") String hosts) {
        HttpHost[] httpHosts = Arrays.stream(hosts.split(","))
                .map(String::trim)
                .map(hostPort -> {
                    String[] parts = hostPort.split(":");
                    return new HttpHost(parts[0], Integer.parseInt(parts[1]), "http");
                })
                .toArray(HttpHost[]::new);
        return RestClient.builder(httpHosts).build();
    }

    @Bean(destroyMethod = "close")
    public ElasticsearchTransport elasticsearchTransport(RestClient restClient) {
        return new RestClientTransport(restClient, new JacksonJsonpMapper());
    }

    @Bean
    public ElasticsearchClient elasticsearchClient(ElasticsearchTransport transport) {
        return new ElasticsearchClient(transport);
    }
}
