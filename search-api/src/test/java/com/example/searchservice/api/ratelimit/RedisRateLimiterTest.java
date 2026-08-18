package com.example.searchservice.api.ratelimit;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RedisRateLimiterTest {

    @Test
    void allowsRequestsUnderTheLimit() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.execute(any(DefaultRedisScript.class), any())).thenReturn(5L);

        RedisRateLimiter limiter = new RedisRateLimiter(redisTemplate);

        assertThat(limiter.tryAcquire("acme", 20)).isTrue();
    }

    @Test
    void rejectsRequestsOverTheLimit() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.execute(any(DefaultRedisScript.class), any())).thenReturn(21L);

        RedisRateLimiter limiter = new RedisRateLimiter(redisTemplate);

        assertThat(limiter.tryAcquire("acme", 20)).isFalse();
    }

    @Test
    void isFailClosedWhenRedisReturnsNoResult() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.execute(any(DefaultRedisScript.class), any())).thenReturn(null);

        RedisRateLimiter limiter = new RedisRateLimiter(redisTemplate);

        assertThat(limiter.tryAcquire("acme", 20)).isFalse();
    }
}
