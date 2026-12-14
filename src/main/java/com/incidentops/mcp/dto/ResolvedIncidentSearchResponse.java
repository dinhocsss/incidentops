package com.incidentops.mcp.dto;

import com.incidentops.service.IncidentModels;

import java.util.List;

public record ResolvedIncidentSearchResponse(
        int totalMatched,
        int returned,
        List<ResolvedIncidentMatchResponse> results
) {
    public ResolvedIncidentSearchResponse {
        results = results == null ? List.of() : List.copyOf(results);
    }

    public static ResolvedIncidentSearchResponse from(IncidentModels.ResolvedIncidentSearchResponse source) {
        List<ResolvedIncidentMatchResponse> matches = source.results().stream()
                .map(ResolvedIncidentMatchResponse::from)
                .toList();
        return new ResolvedIncidentSearchResponse(
                source.totalMatched(),
                source.returned(),
                matches
        );
    }
}
