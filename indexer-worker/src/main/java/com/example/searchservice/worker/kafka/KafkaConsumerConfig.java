package com.example.searchservice.worker.kafka;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.util.backoff.FixedBackOff;

/**
 * 3 retries with a fixed backoff, then the record is published to
 * "document-events.DLT" instead of blocking the partition forever on a
 * poison message.
 */
@Configuration
public class KafkaConsumerConfig {

    @Bean
    public ProducerFactory<String, Object> dltProducerFactory(KafkaProperties kafkaProperties) {
        var props = kafkaProperties.buildProducerProperties(null);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        return new DefaultKafkaProducerFactory<>(props);
    }

    @Bean
    public KafkaTemplate<String, Object> dltKafkaTemplate(ProducerFactory<String, Object> dltProducerFactory) {
        return new KafkaTemplate<>(dltProducerFactory);
    }

    @Bean
    public CommonErrorHandler kafkaErrorHandler(KafkaOperations<String, Object> dltKafkaTemplate) {
        var recoverer = new DeadLetterPublishingRecoverer(dltKafkaTemplate,
                (record, ex) -> new org.apache.kafka.common.TopicPartition(record.topic() + ".DLT", 0));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(500L, 3));
    }

    /**
     * Explicit, named factory for the live "search-indexer" group. Defined
     * by hand (not left to Spring Boot's auto-configured default) because
     * this class also needs a second ConsumerFactory bean for the bootstrap
     * group below — the moment a second ConsumerFactory bean exists in the
     * context, Spring Boot's own auto-configured one backs off
     * (@ConditionalOnMissingBean), so relying on it here would have silently
     * left one of the two listener groups wired to nothing. Owning both
     * explicitly, with distinct names, avoids that trap entirely instead of
     * hoping name-based autowiring resolves it correctly.
     */
    @Bean
    public ConsumerFactory<String, Object> liveConsumerFactory(KafkaProperties kafkaProperties) {
        return new DefaultKafkaConsumerFactory<>(kafkaProperties.buildConsumerProperties(null));
    }

    /**
     * Its own consumer group, separate from the live listener's
     * "search-indexer" group: a distinct group means a distinct set of
     * broker-tracked offsets and a distinct lag metric, so a huge bootstrap
     * backlog is visible on its own and never shows up as (or gets
     * remediated as) live-path lag.
     */
    @Bean
    public ConsumerFactory<String, Object> bootstrapConsumerFactory(
            KafkaProperties kafkaProperties,
            @Value("${app.kafka.bootstrap-consumer-group}") String bootstrapGroupId) {
        var props = kafkaProperties.buildConsumerProperties(null);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, bootstrapGroupId);
        return new DefaultKafkaConsumerFactory<>(props);
    }

    /**
     * Concurrency = partition count: Spring spins up that many consumer
     * threads (each with its own Consumer instance) within this one JVM,
     * one thread per partition. This is partition-level parallelism, which
     * preserves the per-tenant ordering guarantee (document-events is keyed
     * by tenantId) — a thread owns whole partitions, so it never
     * interleaves two events for the same tenant. That's different from,
     * and safer than, handing records from a single poll to a shared
     * worker thread pool (the pattern for parallelizing *within* a
     * partition), which would need its own re-sharding by key to avoid
     * breaking that ordering guarantee. Horizontal scaling (more
     * indexer-worker replicas) adds more such threads across processes, up
     * to the same partition-count ceiling.
     */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> kafkaListenerContainerFactory(
            @Qualifier("liveConsumerFactory") ConsumerFactory<String, Object> consumerFactory,
            CommonErrorHandler kafkaErrorHandler,
            @Value("${app.kafka.partitions}") int partitions) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, Object>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(kafkaErrorHandler);
        factory.setConcurrency(partitions);
        return factory;
    }

    /**
     * Separate factory for the single-partition DLT topics — reusing the
     * main factory's concurrency=partitions setting here would spin up 11
     * idle consumer threads with nothing to be assigned (harmless, but
     * pointless connection/rebalance overhead). Shared between the live and
     * bootstrap DLTs since DLT volume is always low regardless of source.
     */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> dltListenerContainerFactory(
            @Qualifier("liveConsumerFactory") ConsumerFactory<String, Object> consumerFactory,
            CommonErrorHandler kafkaErrorHandler) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, Object>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(kafkaErrorHandler);
        factory.setConcurrency(1);
        return factory;
    }

    /**
     * Deliberately low, fixed concurrency (not tied to bootstrap-partitions
     * the way the live factory is tied to partitions): the live listener
     * already gets isolation from having its own topic, partitions, and
     * consumer group, but capping this at 2 threads regardless of
     * bootstrap-topic partition count also caps how much CPU and how many
     * replica DB connections a huge reindex can consume in this JVM, so it
     * can never crowd out the live listener's threads even under a
     * worst-case backlog.
     */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> bootstrapListenerContainerFactory(
            @Qualifier("bootstrapConsumerFactory") ConsumerFactory<String, Object> bootstrapConsumerFactory,
            CommonErrorHandler kafkaErrorHandler) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, Object>();
        factory.setConsumerFactory(bootstrapConsumerFactory);
        factory.setCommonErrorHandler(kafkaErrorHandler);
        factory.setConcurrency(2);
        return factory;
    }
}
