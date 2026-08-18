package com.example.searchservice.api.cache;

import com.example.searchservice.api.search.SearchFilters;
import com.example.searchservice.api.web.dto.SearchResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Optional;

/**
 * Cache-aside for GET /search results. Keyed on tenant+mode+query+paging so
 * different tenants/pages never collide. TTL-only invalidation (no active
 * bust on write) is a deliberate prototype trade-off — see
 * docs/ARCHITECTURE.md "Caching strategy".
 */
@Component
@Slf4j
public class SearchCacheService {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Duration ttl;

    public SearchCacheService(StringRedisTemplate redisTemplate,
                               ObjectMapper objectMapper,
                               @Value("${app.search-cache.ttl-seconds}") long ttlSeconds) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.ttl = Duration.ofSeconds(ttlSeconds);
    }

    public Optional<SearchResponse> get(String cacheKey) {
        try {
            String json = redisTemplate.opsForValue().get(cacheKey);
            if (json == null) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, SearchResponse.class));
        } catch (Exception e) {
            log.warn("Search cache read failed, treating as miss: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public void put(String cacheKey, SearchResponse response) {
        try {
            redisTemplate.opsForValue().set(cacheKey, objectMapper.writeValueAsString(response), ttl);
        } catch (Exception e) {
            log.warn("Search cache write failed: {}", e.getMessage());
        }
    }

    public String buildKey(String tenantId, String mode, String query, SearchFilters filters, int page, int size) {
        String raw = tenantId + ":" + mode + ":" + query + ":"
                + nullToEmpty(filters.tag()) + ":" + nullToEmpty(filters.visibleTo()) + ":"
                + nullToEmpty(filters.principalId()) + ":" + nullToEmpty(filters.role()) + ":"
                + page + ":" + size;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("search:");
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "search:" + raw.hashCode();
        }
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
