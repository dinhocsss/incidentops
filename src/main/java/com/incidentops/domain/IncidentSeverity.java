package com.incidentops.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

public enum IncidentSeverity {
    CRITICAL(1),
    HIGH(2),
    MEDIUM(3),
    LOW(4);

    private static final String ALLOWED_VALUES = Arrays.stream(values())
            .map(Enum::name)
            .collect(Collectors.joining(", "));

    private final int priorityOrder;

    IncidentSeverity(int priorityOrder) {
        this.priorityOrder = priorityOrder;
    }

    public int priorityOrder() {
        return priorityOrder;
    }

    public static IncidentSeverity parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw IncidentOpsException.validationError(
                    "severity is required. Allowed values: " + ALLOWED_VALUES + ".");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return IncidentSeverity.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw IncidentOpsException.validationError(
                    "Invalid severity '" + raw.trim() + "'. Allowed values: " + ALLOWED_VALUES + ".");
        }
    }
}
