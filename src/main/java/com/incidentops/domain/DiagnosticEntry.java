package com.incidentops.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(
        name = "diagnostic_entries",
        indexes = {
                @Index(name = "idx_diag_incident_norm_action", columnList = "incident_id, normalized_action"),
                @Index(name = "idx_diag_incident_created_at", columnList = "incident_id, created_at")
        }
)
public class DiagnosticEntry {

    public static final int MAX_HYPOTHESIS_LENGTH = 1000;
    public static final int MAX_ACTION_TAKEN_LENGTH = 1000;
    public static final int MAX_EVIDENCE_LENGTH = 4000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "incident_id", nullable = false)
    private Incident incident;

    @Column(nullable = false, length = MAX_HYPOTHESIS_LENGTH)
    private String hypothesis;

    @Column(name = "action_taken", nullable = false, length = MAX_ACTION_TAKEN_LENGTH)
    private String actionTaken;

    @Column(name = "normalized_action", nullable = false, length = MAX_ACTION_TAKEN_LENGTH)
    private String normalizedAction;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DiagnosticResult result;

    @Column(length = MAX_EVIDENCE_LENGTH)
    private String evidence;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected DiagnosticEntry() {
    }

    private DiagnosticEntry(
            Incident incident,
            String hypothesis,
            String actionTaken,
            String normalizedAction,
            DiagnosticResult result,
            String evidence,
            Instant createdAt
    ) {
        this.incident = incident;
        this.hypothesis = hypothesis;
        this.actionTaken = actionTaken;
        this.normalizedAction = normalizedAction;
        this.result = result;
        this.evidence = evidence;
        this.createdAt = createdAt;
    }

    public static DiagnosticEntry create(
            Incident incident,
            String hypothesis,
            String actionTaken,
            String normalizedAction,
            DiagnosticResult result,
            String evidence,
            Instant now
    ) {
        Objects.requireNonNull(incident, "incident must not be null");
        String validHypothesis = requireText("hypothesis", hypothesis, MAX_HYPOTHESIS_LENGTH);
        String validActionTaken = requireText("actionTaken", actionTaken, MAX_ACTION_TAKEN_LENGTH);
        String validNormalizedAction = requireText("normalizedAction", normalizedAction, MAX_ACTION_TAKEN_LENGTH);
        if (result == null) {
            throw IncidentOpsException.validationError("result is required.");
        }
        String validEvidence = optionalText("evidence", evidence, MAX_EVIDENCE_LENGTH);
        Instant timestamp = Objects.requireNonNull(now, "timestamp must not be null");

        return new DiagnosticEntry(
                incident,
                validHypothesis,
                validActionTaken,
                validNormalizedAction,
                result,
                validEvidence,
                timestamp
        );
    }

    private static String requireText(String fieldName, String value, int maxLength) {
        if (value == null || value.isBlank()) {
            throw IncidentOpsException.validationError(fieldName + " is required and must not be blank.");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw IncidentOpsException.validationError(
                    fieldName + " exceeds maximum length of " + maxLength + " characters.");
        }
        return trimmed;
    }

    private static String optionalText(String fieldName, String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw IncidentOpsException.validationError(
                    fieldName + " exceeds maximum length of " + maxLength + " characters.");
        }
        return trimmed;
    }

    public Long getId() {
        return id;
    }

    public Incident getIncident() {
        return incident;
    }

    public String getHypothesis() {
        return hypothesis;
    }

    public String getActionTaken() {
        return actionTaken;
    }

    public String getNormalizedAction() {
        return normalizedAction;
    }

    public DiagnosticResult getResult() {
        return result;
    }

    public String getEvidence() {
        return evidence;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
