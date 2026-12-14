package com.incidentops.mcp.dto;

import com.incidentops.domain.IncidentSeverity;
import com.incidentops.domain.IncidentStatus;
import com.incidentops.service.IncidentModels;

import java.time.Instant;
import java.util.List;

public record IncidentDetailResponse(
        Long id,
        String title,
        String description,
        String serviceName,
        IncidentSeverity severity,
        IncidentStatus status,
        String errorCode,
        List<String> tags,
        String rootCause,
        String resolutionSummary,
        Instant createdAt,
        Instant updatedAt,
        Instant resolvedAt,
        List<String> ruledOutActions,
        List<DiagnosticEntryResponse> diagnostics
) {
    public IncidentDetailResponse {
        tags = tags == null ? List.of() : List.copyOf(tags);
        ruledOutActions = ruledOutActions == null ? List.of() : List.copyOf(ruledOutActions);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }

    public static IncidentDetailResponse from(IncidentModels.IncidentDetailResponse source) {
        List<DiagnosticEntryResponse> entries = source.diagnostics().stream()
                .map(DiagnosticEntryResponse::from)
                .toList();
        return new IncidentDetailResponse(
                source.id(),
                source.title(),
                source.description(),
                source.serviceName(),
                source.severity(),
                source.status(),
                source.errorCode(),
                source.tags(),
                source.rootCause(),
                source.resolutionSummary(),
                source.createdAt(),
                source.updatedAt(),
                source.resolvedAt(),
                source.ruledOutActions(),
                entries
        );
    }
}
