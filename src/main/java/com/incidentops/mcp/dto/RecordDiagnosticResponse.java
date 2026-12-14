package com.incidentops.mcp.dto;

import com.incidentops.domain.IncidentStatus;
import com.incidentops.service.IncidentModels;

public record RecordDiagnosticResponse(
        Long incidentId,
        IncidentStatus incidentStatus,
        boolean statusTransitioned,
        DiagnosticEntryResponse entry
) {
    public static RecordDiagnosticResponse from(IncidentModels.RecordDiagnosticResponse source) {
        return new RecordDiagnosticResponse(
                source.incidentId(),
                source.incidentStatus(),
                source.statusTransitioned(),
                DiagnosticEntryResponse.from(source.entry())
        );
    }
}
