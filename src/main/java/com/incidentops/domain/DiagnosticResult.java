package com.incidentops.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

public enum DiagnosticResult {
    CONFIRMED,
    RULED_OUT,
    INCONCLUSIVE;

    private static final String ALLOWED_VALUES = Arrays.stream(values())
            .map(Enum::name)
            .collect(Collectors.joining(", "));

    public static DiagnosticResult parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw IncidentOpsException.validationError(
                    "result is required. Allowed values: " + ALLOWED_VALUES + ".");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return DiagnosticResult.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw IncidentOpsException.validationError(
                    "Invalid diagnostic result '" + raw.trim() + "'. Allowed values: " + ALLOWED_VALUES + ".");
        }
    }
}
