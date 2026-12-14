package com.incidentops.mcp.dto;

import com.incidentops.domain.IncidentSeverity;
import com.incidentops.domain.IncidentStatus;
import com.incidentops.service.IncidentModels;

import java.time.Instant;
import java.util.List;

public record IncidentSummaryResponse(
        Long id,
        String title,
        String serviceName,
        IncidentSeverity severity,
        IncidentStatus status,
        String errorCode,
        List<String> tags,
        long diagnosticCount,
        Instant createdAt,
        Instant updatedAt
) {
    public IncidentSummaryResponse {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public static IncidentSummaryResponse from(IncidentModels.IncidentSummaryResponse source) {
        return new IncidentSummaryResponse(
                source.id(),
                source.title(),
                source.serviceName(),
                source.severity(),
                source.status(),
                source.errorCode(),
                source.tags(),
                source.diagnosticCount(),
                source.createdAt(),
                source.updatedAt()
        );
    }
}
