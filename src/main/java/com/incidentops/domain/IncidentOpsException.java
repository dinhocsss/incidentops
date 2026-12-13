package com.incidentops.domain;

import java.util.Objects;

public class IncidentOpsException extends RuntimeException {

    private final ErrorCode errorCode;

    public IncidentOpsException(ErrorCode errorCode, String message) {
        super(Objects.requireNonNull(message, "message must not be null"));
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public String toFormattedMessage() {
        return "[" + errorCode.name() + "] " + getMessage();
    }

    public static IncidentOpsException validationError(String message) {
        return new IncidentOpsException(ErrorCode.VALIDATION_ERROR, message);
    }

    public static IncidentOpsException incidentNotFound(Long incidentId) {
        return new IncidentOpsException(
                ErrorCode.INCIDENT_NOT_FOUND,
                "Incident with id " + incidentId + " was not found. Verify the incidentId and try again.");
    }

    public static IncidentOpsException incidentAlreadyResolved(Long incidentId) {
        String target = incidentId != null ? "Incident " + incidentId : "Incident";
        return new IncidentOpsException(
                ErrorCode.INCIDENT_ALREADY_RESOLVED,
                target + " is already RESOLVED and cannot be modified. Create a new incident if the issue recurred.");
    }

    public static IncidentOpsException duplicateDiagnostic(String message) {
        return new IncidentOpsException(ErrorCode.DUPLICATE_DIAGNOSTIC, message);
    }

    public static IncidentOpsException runbookNotFound(String runbookId) {
        return new IncidentOpsException(
                ErrorCode.RUNBOOK_NOT_FOUND,
                "Runbook '" + runbookId + "' was not found. Use search_runbooks to discover available runbook IDs.");
    }
}
