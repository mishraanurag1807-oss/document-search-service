package com.example.searchservice.api.web;

import com.example.searchservice.api.repository.TenantRepository;
import com.example.searchservice.common.entity.Tenant;
import com.example.searchservice.common.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class TenantResolutionFilterTest {

    private final TenantRepository tenantRepository = mock(TenantRepository.class);
    private final TenantResolutionFilter filter = new TenantResolutionFilter(tenantRepository, new ObjectMapper());

    @Test
    void rejectsRequestsMissingTheTenantHeader() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mockResponse();
        FilterChain chain = mock(FilterChain.class);
        when(request.getRequestURI()).thenReturn("/documents");

        filter.doFilter(request, response, chain);

        verify(response).setStatus(400);
        verifyNoInteractions(chain);
    }

    @Test
    void rejectsUnknownTenants() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mockResponse();
        FilterChain chain = mock(FilterChain.class);
        when(request.getRequestURI()).thenReturn("/documents");
        when(request.getHeader("X-Tenant-Id")).thenReturn("ghost-corp");
        when(tenantRepository.findById("ghost-corp")).thenReturn(Optional.empty());

        filter.doFilter(request, response, chain);

        verify(response).setStatus(403);
        verifyNoInteractions(chain);
    }

    @Test
    void allowsKnownActiveTenantsAndClearsContextAfterward() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mockResponse();
        FilterChain chain = mock(FilterChain.class);
        when(request.getRequestURI()).thenReturn("/documents");
        when(request.getHeader("X-Tenant-Id")).thenReturn("acme");
        Tenant tenant = Tenant.builder().tenantId("acme").name("Acme Corp").active(true).build();
        when(tenantRepository.findById("acme")).thenReturn(Optional.of(tenant));

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        verify(request).setAttribute("tenant", tenant);
        assertThatTenantContextIsCleared();
    }

    private void assertThatTenantContextIsCleared() {
        assertThat((Object) captureContextOrNull()).isNull();
    }

    private Object captureContextOrNull() {
        try {
            return TenantContext.get();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    private HttpServletResponse mockResponse() throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter sw = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(sw));
        return response;
    }
}
