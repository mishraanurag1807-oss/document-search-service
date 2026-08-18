package com.example.searchservice.api.web;

import com.example.searchservice.api.ratelimit.RedisRateLimiter;
import com.example.searchservice.common.entity.Tenant;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;

/**
 * Runs after tenant resolution (Order 2) so it has the tenant's configured
 * rate limit available. Backed by Redis so the limit is enforced correctly
 * across however many search-api replicas are running, not per-instance.
 */
@Component
@Order(2)
public class RateLimitFilter extends OncePerRequestFilter {

    private final RedisRateLimiter rateLimiter;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RedisRateLimiter rateLimiter, ObjectMapper objectMapper) {
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/health") || path.startsWith("/actuator");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Object tenantAttr = request.getAttribute("tenant");
        if (!(tenantAttr instanceof Tenant tenant)) {
            // Tenant filter didn't run/allow this request through; let it be handled elsewhere.
            chain.doFilter(request, response);
            return;
        }

        if (!rateLimiter.tryAcquire(tenant.getTenantId(), tenant.getRateLimitPerSecond())) {
            response.setStatus(429);
            response.setContentType("application/json");
            response.setHeader("Retry-After", "1");
            response.getWriter().write(objectMapper.writeValueAsString(Map.of(
                    "error", "rate_limited",
                    "message", "Rate limit of " + tenant.getRateLimitPerSecond() + " req/s exceeded for tenant " + tenant.getTenantId()
            )));
            return;
        }

        chain.doFilter(request, response);
    }
}
