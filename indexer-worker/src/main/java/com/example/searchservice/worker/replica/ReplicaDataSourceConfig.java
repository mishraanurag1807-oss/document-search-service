package com.example.searchservice.worker.replica;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * A second, independent DataSource pointed at the Postgres read replica.
 *
 * This explicitly redefines the primary DataSource too (rather than
 * relying on Spring Boot's auto-configured one) — that's not optional
 * ceremony: several of Boot's auto-configurations that depend on DataSource
 * (JdbcTemplateAutoConfiguration among them) are conditioned on there being
 * exactly one DataSource candidate. Adding a second, unqualified DataSource
 * bean without marking one @Primary makes that condition fail and silently
 * disables those auto-configurations — which would break JPA/
 * DocumentRepository, not just the new replica-read path. Defining our own
 * @Primary DataSource here (Spring Boot's officially documented pattern for
 * "two DataSources in one app") makes Boot's own DataSourceAutoConfiguration
 * back off (it's @ConditionalOnMissingBean(DataSource.class)) and leaves
 * exactly two unambiguous DataSource beans: this @Primary one (backing JPA/
 * DocumentRepository — writes only) and replicaDataSource (backing
 * ReplicaDocumentReader — reads only).
 */
@Configuration
public class ReplicaDataSourceConfig {

    @Primary
    @Bean
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties primaryDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Primary
    @Bean
    public DataSource primaryDataSource(DataSourceProperties primaryDataSourceProperties) {
        return primaryDataSourceProperties.initializeDataSourceBuilder().build();
    }

    @Bean
    @ConfigurationProperties("app.replica-datasource")
    public DataSourceProperties replicaDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    public DataSource replicaDataSource(@Qualifier("replicaDataSourceProperties") DataSourceProperties replicaDataSourceProperties) {
        return replicaDataSourceProperties.initializeDataSourceBuilder().build();
    }

    @Bean
    public JdbcTemplate replicaJdbcTemplate(@Qualifier("replicaDataSource") DataSource replicaDataSource) {
        return new JdbcTemplate(replicaDataSource);
    }
}
