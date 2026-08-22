package com.example.searchservice.api.web;

import com.example.searchservice.api.repository.TenantRepository;
import com.example.searchservice.common.entity.Tenant;
import com.example.searchservice.common.tenant.TenantContext;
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
import java.util.Optional;

/**
 * Resolves and validates X-Tenant-Id on every request before any handler
 * runs, so a missing/unknown/deactivated tenant never reaches business
 * logic. This is the first of several tenant-isolation layers: repository
 * queries and every Elasticsearch filter all also
 * scope by tenant independently (defense in depth).
 */
@Component
@Order(1)
public class TenantResolutionFilter extends OncePerRequestFilter {

    public static final String TENANT_HEADER = "X-Tenant-Id";

    private final TenantRepository tenantRepository;
    private final ObjectMapper objectMapper;

    public TenantResolutionFilter(TenantRepository tenantRepository, ObjectMapper objectMapper) {
        this.tenantRepository = tenantRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/health") || path.startsWith("/actuator") || path.startsWith("/version")
                || path.startsWith("/admin");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Header takes priority when both are present. The ?tenant= fallback exists
        // only so GET /search?q=&tenant= (the assignment's literal endpoint signature)
        // works without the header; it carries the same trust level as the header
        // itself (see PRODUCTION_READINESS.md's Security section on X-Tenant-Id).
        String tenantId = request.getHeader(TENANT_HEADER);
        if (tenantId == null || tenantId.isBlank()) {
            tenantId = request.getParameter("tenant");
        }

        if (tenantId == null || tenantId.isBlank()) {
            writeError(response, HttpServletResponse.SC_BAD_REQUEST, "missing_tenant",
                    "Required header '" + TENANT_HEADER + "' (or '?tenant=' query param) was not supplied");
            return;
        }

        Optional<Tenant> tenant = tenantRepository.findById(tenantId);
        if (tenant.isEmpty() || !tenant.get().isActive()) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN, "unknown_tenant",
                    "Tenant '" + tenantId + "' is not recognized or is inactive");
            return;
        }

        try {
            TenantContext.set(tenantId);
            request.setAttribute("tenant", tenant.get());
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }

    private void writeError(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write(objectMapper.writeValueAsString(Map.of("error", code, "message", message)));
    }
}
