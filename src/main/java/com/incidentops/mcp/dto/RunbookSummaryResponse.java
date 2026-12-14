package com.incidentops.mcp.dto;

import com.incidentops.service.RunbookSearchResult.RunbookSearchItem;

import java.util.List;

public record RunbookSummaryResponse(
        String runbookId,
        String title,
        String summary,
        List<String> services,
        List<String> errorCodes,
        List<String> tags,
        int score
) {
    public RunbookSummaryResponse {
        services = services == null ? List.of() : List.copyOf(services);
        errorCodes = errorCodes == null ? List.of() : List.copyOf(errorCodes);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public static RunbookSummaryResponse from(RunbookSearchItem item) {
        return new RunbookSummaryResponse(
                item.runbookId(),
                item.title(),
                item.summary(),
                item.services(),
                item.errorCodes(),
                item.tags(),
                item.score()
        );
    }
}
