package com.incidentops.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Entity
@Table(name = "incidents")
public class Incident {

    public static final int MAX_TITLE_LENGTH = 200;
    public static final int MAX_DESCRIPTION_LENGTH = 4000;
    public static final int MAX_SERVICE_NAME_LENGTH = 120;
    public static final int MAX_ERROR_CODE_LENGTH = 150;
    public static final int MAX_TAG_LENGTH = 100;
    public static final int MAX_ROOT_CAUSE_LENGTH = 2000;
    public static final int MAX_RESOLUTION_SUMMARY_LENGTH = 4000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = MAX_TITLE_LENGTH)
    private String title;

    @Column(nullable = false, length = MAX_DESCRIPTION_LENGTH)
    private String description;

    @Column(name = "service_name", nullable = false, length = MAX_SERVICE_NAME_LENGTH)
    private String serviceName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IncidentSeverity severity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IncidentStatus status;

    @Column(name = "error_code", length = MAX_ERROR_CODE_LENGTH)
    private String errorCode;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "incident_tags", joinColumns = @JoinColumn(name = "incident_id"))
    @Column(name = "tag", nullable = false, length = MAX_TAG_LENGTH)
    private Set<String> tags = new LinkedHashSet<>();

    @Column(name = "root_cause", length = MAX_ROOT_CAUSE_LENGTH)
    private String rootCause;

    @Column(name = "resolution_summary", length = MAX_RESOLUTION_SUMMARY_LENGTH)
    private String resolutionSummary;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    protected Incident() {
    }

    private Incident(
            String title,
            String description,
            String serviceName,
            IncidentSeverity severity,
            String errorCode,
            Set<String> tags,
            Instant now
    ) {
        this.title = title;
        this.description = description;
        this.serviceName = serviceName;
        this.severity = severity;
        this.status = IncidentStatus.OPEN;
        this.errorCode = errorCode;
        this.tags = new LinkedHashSet<>(tags);
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static Incident create(
            String title,
            String description,
            String serviceName,
            IncidentSeverity severity,
            String errorCode,
            Collection<String> rawTags,
            Instant now
    ) {
        String validTitle = requireText("title", title, MAX_TITLE_LENGTH);
        String validDescription = requireText("description", description, MAX_DESCRIPTION_LENGTH);
        String validServiceName = requireText("serviceName", serviceName, MAX_SERVICE_NAME_LENGTH);
        if (severity == null) {
            throw IncidentOpsException.validationError("severity is required.");
        }
        String validErrorCode = optionalText("errorCode", errorCode, MAX_ERROR_CODE_LENGTH);
        Set<String> normalizedTags = normalizeTags(rawTags);
        Instant timestamp = Objects.requireNonNull(now, "timestamp must not be null");

        return new Incident(
                validTitle,
                validDescription,
                validServiceName,
                severity,
                validErrorCode,
                normalizedTags,
                timestamp
        );
    }

    public void ensureNotResolved() {
        if (this.status == IncidentStatus.RESOLVED) {
            throw IncidentOpsException.incidentAlreadyResolved(this.id);
        }
    }

    /**
     * Applies the deterministic diagnostic activity transition:
     * OPEN -> INVESTIGATING (returns true), INVESTIGATING -> INVESTIGATING (returns false),
     * RESOLVED -> throws [INCIDENT_ALREADY_RESOLVED].
     */
    public boolean registerDiagnosticActivity(Instant now) {
        ensureNotResolved();
        Instant timestamp = Objects.requireNonNull(now, "timestamp must not be null");
        boolean transitioned = false;
        if (this.status == IncidentStatus.OPEN) {
            this.status = IncidentStatus.INVESTIGATING;
            transitioned = true;
        }
        this.updatedAt = timestamp;
        return transitioned;
    }

    /**
     * Transitions an OPEN or INVESTIGATING incident to terminal state RESOLVED.
     */
    public void resolve(String rootCause, String resolutionSummary, Instant now) {
        ensureNotResolved();
        String validRootCause = requireText("rootCause", rootCause, MAX_ROOT_CAUSE_LENGTH);
        String validResolutionSummary = requireText("resolutionSummary", resolutionSummary, MAX_RESOLUTION_SUMMARY_LENGTH);
        Instant timestamp = Objects.requireNonNull(now, "timestamp must not be null");

        this.rootCause = validRootCause;
        this.resolutionSummary = validResolutionSummary;
        this.status = IncidentStatus.RESOLVED;
        this.resolvedAt = timestamp;
        this.updatedAt = timestamp;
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

    private static Set<String> normalizeTags(Collection<String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String tag : rawTags) {
            if (tag == null || tag.isBlank()) {
                continue;
            }
            String clean = tag.trim().toLowerCase(Locale.ROOT);
            if (clean.length() > MAX_TAG_LENGTH) {
                throw IncidentOpsException.validationError(
                        "tag exceeds maximum length of " + MAX_TAG_LENGTH + " characters.");
            }
            normalized.add(clean);
        }
        return normalized;
    }

    public Long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public String getServiceName() {
        return serviceName;
    }

    public IncidentSeverity getSeverity() {
        return severity;
    }

    public IncidentStatus getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public Set<String> getTags() {
        return Collections.unmodifiableSet(tags);
    }

    public String getRootCause() {
        return rootCause;
    }

    public String getResolutionSummary() {
        return resolutionSummary;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }
}
