package com.instanceguard.problemapi.web.dto;

import java.util.List;

/** One page of problems plus the pagination metadata needed by the dashboard. */
public record ProblemPage(
        List<ProblemSummary> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {

    public ProblemPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
