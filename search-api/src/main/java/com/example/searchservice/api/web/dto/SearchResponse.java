package com.example.searchservice.api.web.dto;

import java.util.List;
import java.util.Map;

public record SearchResponse(
        long total,
        long tookMs,
        boolean cached,
        String mode,
        List<SearchResultItem> results,
        Map<String, List<FacetBucket>> facets
) {
}
