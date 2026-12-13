package com.incidentops.service;

import java.util.List;

public record RunbookDocument(
        String runbookId,
        String title,
        String summary,
        List<String> services,
        List<String> errorCodes,
        List<String> tags,
        String content
) {
    public RunbookDocument {
        services = services == null ? List.of() : List.copyOf(services);
        errorCodes = errorCodes == null ? List.of() : List.copyOf(errorCodes);
        tags = tags == null ? List.of() : List.copyOf(tags);
        content = content == null ? "" : content;
    }
}
