package com.example.searchservice.api.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SearchCacheServiceTest {

    private final SearchCacheService cacheService =
            new SearchCacheService(mock(StringRedisTemplate.class), new ObjectMapper(), 30);

    @Test
    void sameInputsProduceTheSameKey() {
        String key1 = cacheService.buildKey("acme", "keyword", "invoice", null, 0, 10);
        String key2 = cacheService.buildKey("acme", "keyword", "invoice", null, 0, 10);

        assertThat(key1).isEqualTo(key2);
    }

    @Test
    void differentTenantsProduceDifferentKeys() {
        String acmeKey = cacheService.buildKey("acme", "keyword", "invoice", null, 0, 10);
        String globexKey = cacheService.buildKey("globex", "keyword", "invoice", null, 0, 10);

        assertThat(acmeKey).isNotEqualTo(globexKey);
    }

    @Test
    void differentPagesProduceDifferentKeys() {
        String page0 = cacheService.buildKey("acme", "keyword", "invoice", null, 0, 10);
        String page1 = cacheService.buildKey("acme", "keyword", "invoice", null, 1, 10);

        assertThat(page0).isNotEqualTo(page1);
    }

    @Test
    void differentTagsProduceDifferentKeys() {
        String noTag = cacheService.buildKey("acme", "keyword", "invoice", null, 0, 10);
        String withTag = cacheService.buildKey("acme", "keyword", "invoice", "finance", 0, 10);

        assertThat(noTag).isNotEqualTo(withTag);
    }
}
