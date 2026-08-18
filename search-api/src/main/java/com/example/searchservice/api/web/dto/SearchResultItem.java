package com.example.searchservice.api.web.dto;

import java.util.List;
import java.util.UUID;

public record SearchResultItem(
        UUID id,
        String title,
        List<String> highlights,
        double score
) {
}
