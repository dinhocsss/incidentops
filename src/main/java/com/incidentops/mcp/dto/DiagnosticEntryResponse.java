package com.incidentops.mcp.dto;

import com.incidentops.domain.DiagnosticResult;
import com.incidentops.service.IncidentModels;

import java.time.Instant;

public record DiagnosticEntryResponse(
        Long id,
        String hypothesis,
        String actionTaken,
        DiagnosticResult result,
        String evidence,
        Instant createdAt
) {
    public static DiagnosticEntryResponse from(IncidentModels.DiagnosticEntryResponse source) {
        return new DiagnosticEntryResponse(
                source.id(),
                source.hypothesis(),
                source.actionTaken(),
                source.result(),
                source.evidence(),
                source.createdAt()
        );
    }
}
