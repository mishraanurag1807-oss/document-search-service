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
}
