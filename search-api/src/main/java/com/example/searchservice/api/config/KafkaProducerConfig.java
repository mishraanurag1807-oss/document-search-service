package com.example.searchservice.api.config;

import com.example.searchservice.common.event.DocumentIndexEvent;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JsonSerializer;

/**
 * Explicit producer bean typed to DocumentIndexEvent so Spring's generic
 * autowiring is unambiguous (relying on the auto-configured raw
 * KafkaTemplate<Object,Object> for a strongly-typed injection point is a
 * common source of "no qualifying bean" surprises).
 */
@Configuration
public class KafkaProducerConfig {

    @Bean
    public ProducerFactory<String, DocumentIndexEvent> documentEventProducerFactory(KafkaProperties kafkaProperties) {
        var props = kafkaProperties.buildProducerProperties(null);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        return new DefaultKafkaProducerFactory<>(props);
    }

    @Bean
    public KafkaTemplate<String, DocumentIndexEvent> documentEventKafkaTemplate(
            ProducerFactory<String, DocumentIndexEvent> documentEventProducerFactory) {
        return new KafkaTemplate<>(documentEventProducerFactory);
    }
}
