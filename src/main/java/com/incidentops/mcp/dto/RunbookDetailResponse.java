package com.incidentops.mcp.dto;

import com.incidentops.service.RunbookDocument;

import java.util.List;

public record RunbookDetailResponse(
        String runbookId,
        String title,
        String summary,
        List<String> services,
        List<String> errorCodes,
        List<String> tags,
        String content
) {
    public RunbookDetailResponse {
        services = services == null ? List.of() : List.copyOf(services);
        errorCodes = errorCodes == null ? List.of() : List.copyOf(errorCodes);
        tags = tags == null ? List.of() : List.copyOf(tags);
        content = content == null ? "" : content;
    }

    public static RunbookDetailResponse from(RunbookDocument document) {
        return new RunbookDetailResponse(
                document.runbookId(),
                document.title(),
                document.summary(),
                document.services(),
                document.errorCodes(),
                document.tags(),
                document.content()
        );
    }
}
