package com.incidentops.service;

import com.incidentops.domain.DiagnosticResult;
import com.incidentops.domain.IncidentSeverity;
import com.incidentops.domain.IncidentStatus;

import java.time.Instant;
import java.util.List;

public final class IncidentModels {

    private IncidentModels() {
    }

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
    }

    public record OpenIncidentsResponse(
            long totalOpen,
            int returned,
            List<IncidentSummaryResponse> incidents
    ) {
        public OpenIncidentsResponse {
            incidents = incidents == null ? List.of() : List.copyOf(incidents);
        }
    }

    public record DiagnosticEntryResponse(
            Long id,
            String hypothesis,
            String actionTaken,
            DiagnosticResult result,
            String evidence,
            Instant createdAt
    ) {
    }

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
    }

    public record RecordDiagnosticResponse(
            Long incidentId,
            IncidentStatus incidentStatus,
            boolean statusTransitioned,
            DiagnosticEntryResponse entry
    ) {
    }

    public record ResolvedIncidentSearchItem(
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
        public ResolvedIncidentSearchItem {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    public record ResolvedIncidentSearchResponse(
            int totalMatched,
            int returned,
            List<ResolvedIncidentSearchItem> results
    ) {
        public ResolvedIncidentSearchResponse {
            results = results == null ? List.of() : List.copyOf(results);
        }
    }
}
