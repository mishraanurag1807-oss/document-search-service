package com.example.searchservice.api.web;

import com.example.searchservice.api.exception.InvalidSearchQueryException;
import com.example.searchservice.api.search.SearchFilters;
import com.example.searchservice.api.search.SearchOrchestrator;
import com.example.searchservice.api.web.dto.SearchResponse;
import com.example.searchservice.common.tenant.TenantContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

@RestController
public class SearchController {

    // A pathological q= (e.g. thousands of terms, each fanning out into
    // fuzzy/synonym expansion) is real, cheap-to-exploit query-time cost —
    // noted as a gap in PRODUCTION_READINESS.md and closed here with a
    // blunt but effective guardrail: BM25/kNN cost both scale with query
    // complexity, and there's no legitimate document-search use case for a
    // multi-kilobyte query string.
    private static final int MAX_QUERY_LENGTH = 500;
    private static final Set<String> VALID_MODES = Set.of("keyword", "semantic", "hybrid");

    private final SearchOrchestrator searchOrchestrator;

    public SearchController(SearchOrchestrator searchOrchestrator) {
        this.searchOrchestrator = searchOrchestrator;
    }

    @GetMapping("/search")
    public SearchResponse search(
            @RequestParam("q") String query,
            @RequestParam(value = "mode", defaultValue = "keyword") String mode,
            @RequestParam(value = "tag", required = false) String tag,
            @RequestParam(value = "visibleTo", required = false) String visibleTo,
            @RequestParam(value = "principalId", required = false) String principalId,
            @RequestParam(value = "role", required = false) String role,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "10") int size
    ) {
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new InvalidSearchQueryException(
                    "Query exceeds maximum length of " + MAX_QUERY_LENGTH + " characters");
        }
        if (!VALID_MODES.contains(mode)) {
            throw new InvalidSearchQueryException(
                    "mode must be one of " + VALID_MODES + ", got '" + mode + "'");
        }

        int cappedSize = Math.min(size, 100);
        SearchFilters filters = new SearchFilters(tag, visibleTo, principalId, role);
        return searchOrchestrator.search(TenantContext.get(), query, mode, filters, Math.max(page, 0), Math.max(cappedSize, 1));
    }
}
