package com.incidentops.mcp.dto;

import com.incidentops.service.RunbookSearchResult;

import java.util.List;

public record RunbookSearchResponse(
        int totalMatched,
        int returned,
        List<RunbookSummaryResponse> results
) {
    public RunbookSearchResponse {
        results = results == null ? List.of() : List.copyOf(results);
    }

    public static RunbookSearchResponse from(RunbookSearchResult result) {
        List<RunbookSummaryResponse> summaries = result.results().stream()
                .map(RunbookSummaryResponse::from)
                .toList();
        return new RunbookSearchResponse(
                result.totalMatched(),
                result.returned(),
                summaries
        );
    }
}
