package com.incidentops.mcp.dto;

import com.incidentops.service.IncidentModels;

import java.util.List;

public record OpenIncidentsResponse(
        long totalOpen,
        int returned,
        List<IncidentSummaryResponse> incidents
) {
    public OpenIncidentsResponse {
        incidents = incidents == null ? List.of() : List.copyOf(incidents);
    }

    public static OpenIncidentsResponse from(IncidentModels.OpenIncidentsResponse source) {
        List<IncidentSummaryResponse> summaries = source.incidents().stream()
                .map(IncidentSummaryResponse::from)
                .toList();
        return new OpenIncidentsResponse(
                source.totalOpen(),
                source.returned(),
                summaries
        );
    }
}
