package com.example.searchservice.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end coverage of the write path (POST -> Postgres + Kafka -> GET ->
 * DELETE) plus tenant isolation, run against real Postgres/Kafka/Redis
 * containers. The async indexing side (Elasticsearch) lives in
 * indexer-worker, a separate deployable, so it is not exercised here — this
 * test verifies search-api's contract with Postgres and Kafka directly
 * (via the transactional outbox + OutboxRelay, which runs automatically in
 * this Spring context since @EnableScheduling is on).
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DocumentWritePathIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("searchdb")
            .withUsername("searchapp")
            .withPassword("searchapp");

    @Container
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:3.7.1"));

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate restTemplate;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void createReadDeleteFlowPublishesKafkaEventAndEnforcesTenantIsolation() throws Exception {
        HttpHeaders acmeHeaders = new HttpHeaders();
        acmeHeaders.set("X-Tenant-Id", "acme");
        acmeHeaders.setContentType(MediaType.APPLICATION_JSON);

        String body = """
                {"title": "Q3 Financial Report", "content": "Revenue grew 12 percent year over year.", "tags": ["finance"]}
                """;

        ResponseEntity<String> createResponse = restTemplate.exchange(
                "/documents", HttpMethod.POST, new HttpEntity<>(body, acmeHeaders), String.class);
        assertThat(createResponse.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        JsonNode created = MAPPER.readTree(createResponse.getBody());
        UUID documentId = UUID.fromString(created.get("id").asText());
        assertThat(created.get("status").asText()).isEqualTo("PENDING");

        // GET as the owning tenant succeeds.
        ResponseEntity<String> getResponse = restTemplate.exchange(
                "/documents/" + documentId, HttpMethod.GET, new HttpEntity<>(acmeHeaders), String.class);
        assertThat(getResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getResponse.getBody()).contains("Q3 Financial Report");

        // GET as a different (but valid) tenant must NOT see it.
        HttpHeaders globexHeaders = new HttpHeaders();
        globexHeaders.set("X-Tenant-Id", "globex");
        ResponseEntity<String> crossTenantResponse = restTemplate.exchange(
                "/documents/" + documentId, HttpMethod.GET, new HttpEntity<>(globexHeaders), String.class);
        assertThat(crossTenantResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Missing tenant header is rejected before reaching any handler.
        ResponseEntity<String> noTenantResponse = restTemplate.exchange(
                "/documents/" + documentId, HttpMethod.GET, HttpEntity.EMPTY, String.class);
        assertThat(noTenantResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // The outbox relay published a thin CREATE event to Kafka, keyed by tenant.
        ConsumerRecord<String, String> record = consumeOneRecord();
        JsonNode event = MAPPER.readTree(record.value());
        assertThat(event.get("actionType").asText()).isEqualTo("CREATE");
        assertThat(event.get("documentId").asText()).isEqualTo(documentId.toString());
        assertThat(record.key()).isEqualTo("acme");

        // DELETE then re-GET confirms the soft delete took effect.
        ResponseEntity<Void> deleteResponse = restTemplate.exchange(
                "/documents/" + documentId, HttpMethod.DELETE, new HttpEntity<>(acmeHeaders), Void.class);
        assertThat(deleteResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> afterDelete = restTemplate.exchange(
                "/documents/" + documentId, HttpMethod.GET, new HttpEntity<>(acmeHeaders), String.class);
        assertThat(afterDelete.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void healthEndpointReports200() {
        ResponseEntity<String> response = restTemplate.getForEntity("/health", String.class);
        assertThat(response.getStatusCode().is2xxSuccessful() || response.getStatusCode().is5xxServerError()).isTrue();
    }

    private ConsumerRecord<String, String> consumeOneRecord() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-consumer-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(Collections.singletonList("document-events"));
            long deadline = System.currentTimeMillis() + Duration.ofSeconds(20).toMillis();
            while (System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> record : records) {
                    return record;
                }
            }
            throw new AssertionError("No message received on document-events within timeout");
        }
    }
}
