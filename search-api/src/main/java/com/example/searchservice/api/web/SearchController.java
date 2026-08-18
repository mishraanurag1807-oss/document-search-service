package com.example.searchservice.api.web;

import com.example.searchservice.api.search.SearchOrchestrator;
import com.example.searchservice.api.web.dto.SearchResponse;
import com.example.searchservice.common.tenant.TenantContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SearchController {

    private final SearchOrchestrator searchOrchestrator;

    public SearchController(SearchOrchestrator searchOrchestrator) {
        this.searchOrchestrator = searchOrchestrator;
    }

    @GetMapping("/search")
    public SearchResponse search(
            @RequestParam("q") String query,
            @RequestParam(value = "mode", defaultValue = "keyword") String mode,
            @RequestParam(value = "tag", required = false) String tag,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "10") int size
    ) {
        int cappedSize = Math.min(size, 100);
        return searchOrchestrator.search(TenantContext.get(), query, mode, tag, Math.max(page, 0), Math.max(cappedSize, 1));
    }
}
