package com.incidentops.mcp.dto;

import com.incidentops.domain.IncidentSeverity;
import com.incidentops.service.IncidentModels;

import java.time.Instant;
import java.util.List;

public record ResolvedIncidentMatchResponse(
        Long id,
        String title,
        String serviceName,
        IncidentSeverity severity,
        String errorCode,
        List<String> tags,
        String rootCause,
        String resolutionSummary,
        Instant resolvedAt,
        int score
) {
    public ResolvedIncidentMatchResponse {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public static ResolvedIncidentMatchResponse from(IncidentModels.ResolvedIncidentSearchItem source) {
        return new ResolvedIncidentMatchResponse(
                source.id(),
                source.title(),
                source.serviceName(),
                source.severity(),
                source.errorCode(),
                source.tags(),
                source.rootCause(),
                source.resolutionSummary(),
                source.resolvedAt(),
                source.score()
        );
    }
}
