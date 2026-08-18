package com.example.searchservice.api.ratelimit;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * Fixed-window-per-second counter in Redis, one INCR + conditional EXPIRE
 * executed atomically via a Lua script so concurrent requests across many
 * search-api instances share a single, consistent per-tenant counter. A
 * true token bucket (burst handling) is the natural next step, called out
 * in the production-readiness doc.
 */
@Component
public class RedisRateLimiter {

    private static final String SCRIPT = """
            local current = redis.call('INCR', KEYS[1])
            if tonumber(current) == 1 then
                redis.call('EXPIRE', KEYS[1], 1)
            end
            return current
            """;

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> script;

    public RedisRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.script = new DefaultRedisScript<>(SCRIPT, Long.class);
    }

    public boolean tryAcquire(String tenantId, int limitPerSecond) {
        long currentSecondBucket = System.currentTimeMillis() / 1000;
        String key = "ratelimit:%s:%d".formatted(tenantId, currentSecondBucket);
        List<String> keys = Collections.singletonList(key);
        Long count = redisTemplate.execute(script, keys);
        return count != null && count <= limitPerSecond;
    }
}
