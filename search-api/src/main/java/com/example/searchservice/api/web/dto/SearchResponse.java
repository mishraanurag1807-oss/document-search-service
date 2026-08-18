package com.example.searchservice.api.web.dto;

import java.util.List;

public record SearchResponse(
        long total,
        long tookMs,
        boolean cached,
        String mode,
        List<SearchResultItem> results
) {
}
