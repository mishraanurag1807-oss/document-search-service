package com.example.searchservice.api.admin;

import com.example.searchservice.api.web.dto.ReindexRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Operator/bootstrap surface — not tenant-scoped through TenantContext like
 * the rest of the API (an operator recovering a dropped index isn't acting
 * as any one tenant). In production this would sit behind its own authz
 * (an admin role/service credential), not the X-Tenant-Id header scheme;
 * noted here rather than built, since there's no real authn/authz on this
 * prototype at all yet (see PRODUCTION_READINESS.md "Security").
 */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private final BootstrapService bootstrapService;

    public AdminController(BootstrapService bootstrapService) {
        this.bootstrapService = bootstrapService;
    }

    @PostMapping("/reindex")
    public Map<String, Object> reindex(@Valid @RequestBody ReindexRequest request) {
        int queued = bootstrapService.reindex(request);
        return Map.of("queued", queued);
    }
}
