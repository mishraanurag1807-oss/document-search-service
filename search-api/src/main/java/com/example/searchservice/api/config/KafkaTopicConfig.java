package com.example.searchservice.api.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic documentEventsTopic(
            @Value("${app.kafka.topic}") String topic,
            @Value("${app.kafka.partitions}") int partitions,
            @Value("${app.kafka.replication-factor}") short replicationFactor) {
        return TopicBuilder.name(topic)
                .partitions(partitions)
                .replicas(replicationFactor)
                .build();
    }

    @Bean
    public NewTopic documentEventsDlt(
            @Value("${app.kafka.topic}") String topic,
            @Value("${app.kafka.replication-factor}") short replicationFactor) {
        return TopicBuilder.name(topic + ".DLT")
                .partitions(1)
                .replicas(replicationFactor)
                .build();
    }

    /**
     * Separate topic for bootstrap/backfill replay traffic (BootstrapService),
     * kept apart from document-events so a large reindex never sits in front
     * of, or gets interleaved with, real-time writes on the live topic. Fewer
     * partitions than the live topic on purpose: this is low-priority,
     * operator-triggered background traffic, not something sized for
     * request-path throughput.
     */
    @Bean
    public NewTopic documentEventsBootstrapTopic(
            @Value("${app.kafka.bootstrap-topic}") String topic,
            @Value("${app.kafka.bootstrap-partitions}") int partitions,
            @Value("${app.kafka.replication-factor}") short replicationFactor) {
        return TopicBuilder.name(topic)
                .partitions(partitions)
                .replicas(replicationFactor)
                .build();
    }

    @Bean
    public NewTopic documentEventsBootstrapDlt(
            @Value("${app.kafka.bootstrap-topic}") String topic,
            @Value("${app.kafka.replication-factor}") short replicationFactor) {
        return TopicBuilder.name(topic + ".DLT")
                .partitions(1)
                .replicas(replicationFactor)
                .build();
    }
}
