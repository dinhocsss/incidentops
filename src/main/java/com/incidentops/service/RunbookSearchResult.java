package com.incidentops.service;

import java.util.List;

public record RunbookSearchResult(
        int totalMatched,
        int returned,
        List<RunbookSearchItem> results
) {
    public RunbookSearchResult {
        results = results == null ? List.of() : List.copyOf(results);
    }

    public record RunbookSearchItem(
            String runbookId,
            String title,
            String summary,
            List<String> services,
            List<String> errorCodes,
            List<String> tags,
            int score
    ) {
        public RunbookSearchItem {
            services = services == null ? List.of() : List.copyOf(services);
            errorCodes = errorCodes == null ? List.of() : List.copyOf(errorCodes);
            tags = tags == null ? List.of() : List.copyOf(tags);
        }

        public static RunbookSearchItem fromDocument(RunbookDocument document, int score) {
            return new RunbookSearchItem(
                    document.runbookId(),
                    document.title(),
                    document.summary(),
                    document.services(),
                    document.errorCodes(),
                    document.tags(),
                    score
            );
        }
    }
}
