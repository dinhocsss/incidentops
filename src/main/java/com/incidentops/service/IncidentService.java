package com.incidentops.service;

import com.incidentops.domain.DiagnosticEntry;
import com.incidentops.domain.DiagnosticResult;
import com.incidentops.domain.Incident;
import com.incidentops.domain.IncidentOpsException;
import com.incidentops.domain.IncidentSeverity;
import com.incidentops.domain.IncidentStatus;
import com.incidentops.repository.DiagnosticEntryRepository;
import com.incidentops.repository.IncidentRepository;
import com.incidentops.service.IncidentModels.DiagnosticEntryResponse;
import com.incidentops.service.IncidentModels.IncidentDetailResponse;
import com.incidentops.service.IncidentModels.IncidentSummaryResponse;
import com.incidentops.service.IncidentModels.OpenIncidentsResponse;
import com.incidentops.service.IncidentModels.RecordDiagnosticResponse;
import com.incidentops.service.IncidentModels.ResolvedIncidentSearchItem;
import com.incidentops.service.IncidentModels.ResolvedIncidentSearchResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class IncidentService {

    public static final int DEFAULT_OPEN_INCIDENTS_LIMIT = 10;
    public static final int DEFAULT_SEARCH_LIMIT = 5;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 20;

    private static final Set<IncidentStatus> OPEN_STATUSES = EnumSet.of(
            IncidentStatus.OPEN,
            IncidentStatus.INVESTIGATING
    );

    private static final Comparator<ResolvedIncidentSearchItem> RESOLVED_SEARCH_COMPARATOR =
            Comparator.comparingInt(ResolvedIncidentSearchItem::score).reversed()
                    .thenComparing(
                            ResolvedIncidentSearchItem::resolvedAt,
                            Comparator.nullsLast(Comparator.reverseOrder())
                    )
                    .thenComparing(
                            ResolvedIncidentSearchItem::id,
                            Comparator.nullsLast(Comparator.reverseOrder())
                    );

    private final IncidentRepository incidentRepository;
    private final DiagnosticEntryRepository diagnosticEntryRepository;
    private final Clock clock;

    @Autowired
    public IncidentService(
            IncidentRepository incidentRepository,
            DiagnosticEntryRepository diagnosticEntryRepository
    ) {
        this(incidentRepository, diagnosticEntryRepository, Clock.systemUTC());
    }

    public IncidentService(
            IncidentRepository incidentRepository,
            DiagnosticEntryRepository diagnosticEntryRepository,
            Clock clock
    ) {
        this.incidentRepository = Objects.requireNonNull(incidentRepository, "incidentRepository must not be null");
        this.diagnosticEntryRepository = Objects.requireNonNull(
                diagnosticEntryRepository, "diagnosticEntryRepository must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Transactional
    public IncidentSummaryResponse createIncident(
            String title,
            String description,
            String serviceName,
            String severity,
            String errorCode,
            List<String> tags
    ) {
        IncidentSeverity parsedSeverity = IncidentSeverity.parse(severity);
        Incident incident = Incident.create(
                title,
                description,
                serviceName,
                parsedSeverity,
                errorCode,
                tags,
                clock.instant()
        );
        Incident saved = incidentRepository.save(incident);
        return toSummaryResponse(saved, 0L);
    }

    @Transactional(readOnly = true)
    public OpenIncidentsResponse listOpenIncidents(String serviceName, String severity, Integer limit) {
        int resolvedLimit = validateLimit(limit, DEFAULT_OPEN_INCIDENTS_LIMIT);
        String serviceNameLower = TextNormalizer.normalizeFilter(serviceName);
        IncidentSeverity parsedSeverity = (severity == null || severity.isBlank())
                ? null
                : IncidentSeverity.parse(severity);

        Page<Long> idPage = incidentRepository.findOpenIncidentIds(
                OPEN_STATUSES,
                serviceNameLower,
                parsedSeverity,
                PageRequest.of(0, resolvedLimit)
        );

        List<Long> orderedIds = idPage.getContent();
        if (orderedIds.isEmpty()) {
            return new OpenIncidentsResponse(idPage.getTotalElements(), 0, List.of());
        }

        Map<Long, Incident> incidentsById = incidentRepository.findAllWithTagsByIdIn(orderedIds).stream()
                .collect(Collectors.toMap(Incident::getId, Function.identity()));

        Map<Long, Long> diagnosticCounts = new HashMap<>();
        for (DiagnosticEntryRepository.IncidentDiagnosticCount row :
                diagnosticEntryRepository.countByIncidentIds(orderedIds)) {
            diagnosticCounts.put(row.getIncidentId(), row.getCount());
        }

        List<IncidentSummaryResponse> summaries = new ArrayList<>(orderedIds.size());
        for (Long id : orderedIds) {
            Incident incident = incidentsById.get(id);
            if (incident != null) {
                long count = diagnosticCounts.getOrDefault(id, 0L);
                summaries.add(toSummaryResponse(incident, count));
            }
        }

        return new OpenIncidentsResponse(idPage.getTotalElements(), summaries.size(), summaries);
    }

    @Transactional(readOnly = true)
    public IncidentDetailResponse getIncidentDetails(Long incidentId) {
        validateIncidentId(incidentId);
        Incident incident = incidentRepository.findWithTagsById(incidentId)
                .orElseThrow(() -> IncidentOpsException.incidentNotFound(incidentId));
        List<DiagnosticEntry> diagnostics = diagnosticEntryRepository
                .findByIncidentIdOrderByCreatedAtAscIdAsc(incidentId);
        return toDetailResponse(incident, diagnostics);
    }

    @Transactional
    public RecordDiagnosticResponse recordDiagnosticEntry(
            Long incidentId,
            String hypothesis,
            String actionTaken,
            String result,
            String evidence,
            Boolean allowRepeat
    ) {
        validateIncidentId(incidentId);
        DiagnosticResult parsedResult = DiagnosticResult.parse(result);
        String normalizedAction = TextNormalizer.normalizeAction(actionTaken);
        if (actionTaken != null && !actionTaken.isBlank() && normalizedAction.isEmpty()) {
            throw IncidentOpsException.validationError(
                    "actionTaken must contain at least one alphanumeric character.");
        }

        Incident incident = incidentRepository.findById(incidentId)
                .orElseThrow(() -> IncidentOpsException.incidentNotFound(incidentId));
        incident.ensureNotResolved();

        boolean repeatAllowed = Boolean.TRUE.equals(allowRepeat);
        if (!repeatAllowed && !normalizedAction.isEmpty()) {
            Optional<DiagnosticEntry> existing = diagnosticEntryRepository
                    .findFirstByIncidentIdAndNormalizedActionOrderByCreatedAtDescIdDesc(incidentId, normalizedAction);
            if (existing.isPresent()) {
                DiagnosticEntry previous = existing.get();
                throw IncidentOpsException.duplicateDiagnostic(
                        "Diagnostic action was already attempted on incident " + incidentId
                                + " (previous entry id=" + previous.getId()
                                + ", actionTaken=\"" + previous.getActionTaken()
                                + "\", result=" + previous.getResult()
                                + "). Resend with allowRepeat=true if re-executing intentionally.");
            }
        }

        Instant now = clock.instant();
        DiagnosticEntry entry = DiagnosticEntry.create(
                incident,
                hypothesis,
                actionTaken,
                normalizedAction,
                parsedResult,
                evidence,
                now
        );
        boolean transitioned = incident.registerDiagnosticActivity(now);
        DiagnosticEntry savedEntry = diagnosticEntryRepository.save(entry);
        incidentRepository.save(incident);

        return new RecordDiagnosticResponse(
                incident.getId(),
                incident.getStatus(),
                transitioned,
                toDiagnosticResponse(savedEntry)
        );
    }

    @Transactional
    public IncidentDetailResponse resolveIncident(Long incidentId, String rootCause, String resolutionSummary) {
        validateIncidentId(incidentId);
        Incident incident = incidentRepository.findWithTagsById(incidentId)
                .orElseThrow(() -> IncidentOpsException.incidentNotFound(incidentId));

        incident.resolve(rootCause, resolutionSummary, clock.instant());
        Incident saved = incidentRepository.save(incident);
        List<DiagnosticEntry> diagnostics = diagnosticEntryRepository
                .findByIncidentIdOrderByCreatedAtAscIdAsc(incidentId);
        return toDetailResponse(saved, diagnostics);
    }

    @Transactional(readOnly = true)
    public ResolvedIncidentSearchResponse searchResolvedIncidents(
            String query,
            String serviceName,
            String errorCode,
            String tag,
            Integer limit
    ) {
        int resolvedLimit = validateLimit(limit, DEFAULT_SEARCH_LIMIT);
        String serviceNameLower = TextNormalizer.normalizeFilter(serviceName);
        String errorCodeLower = TextNormalizer.normalizeFilter(errorCode);
        String tagLower = TextNormalizer.normalizeFilter(tag);

        List<Incident> candidates = incidentRepository.findResolvedWithTags(serviceNameLower, errorCodeLower);
        if (tagLower != null) {
            candidates = candidates.stream()
                    .filter(incident -> incident.getTags().contains(tagLower))
                    .toList();
        }

        boolean hasQuery = query != null && !query.isBlank();
        List<String> tokens = hasQuery ? TextNormalizer.tokenize(query) : List.of();

        List<ResolvedIncidentSearchItem> matched = new ArrayList<>();
        for (Incident incident : candidates) {
            int score = hasQuery ? scoreResolvedIncident(incident, tokens) : 0;
            if (!hasQuery || score > 0) {
                matched.add(toResolvedSearchItem(incident, score));
            }
        }

        matched.sort(RESOLVED_SEARCH_COMPARATOR);

        int totalMatched = matched.size();
        List<ResolvedIncidentSearchItem> limited = matched.stream()
                .limit(resolvedLimit)
                .toList();

        return new ResolvedIncidentSearchResponse(totalMatched, limited.size(), limited);
    }

    /**
     * Deterministic additive scoring per unique query token (case-insensitive):
     * errorCode: +30, title: +15, tags: +15, rootCause: +10, resolutionSummary: +10, description: +5.
     */
    public static int scoreResolvedIncident(Incident incident, List<String> tokens) {
        if (incident == null || tokens == null || tokens.isEmpty()) {
            return 0;
        }
        String errorCodeLower = toLower(incident.getErrorCode());
        String titleLower = toLower(incident.getTitle());
        String rootCauseLower = toLower(incident.getRootCause());
        String resolutionSummaryLower = toLower(incident.getResolutionSummary());
        String descriptionLower = toLower(incident.getDescription());
        List<String> tagsLower = incident.getTags().stream()
                .map(IncidentService::toLower)
                .toList();

        int score = 0;
        for (String token : tokens) {
            if (errorCodeLower.contains(token)) {
                score += 30;
            }
            if (titleLower.contains(token)) {
                score += 15;
            }
            if (tagsLower.stream().anyMatch(tag -> tag.contains(token))) {
                score += 15;
            }
            if (rootCauseLower.contains(token)) {
                score += 10;
            }
            if (resolutionSummaryLower.contains(token)) {
                score += 10;
            }
            if (descriptionLower.contains(token)) {
                score += 5;
            }
        }
        return score;
    }

    public static int validateLimit(Integer limit, int defaultValue) {
        if (limit == null) {
            return defaultValue;
        }
        if (limit < MIN_LIMIT || limit > MAX_LIMIT) {
            throw IncidentOpsException.validationError(
                    "limit must be between " + MIN_LIMIT + " and " + MAX_LIMIT + " (received " + limit + ").");
        }
        return limit;
    }

    private static void validateIncidentId(Long incidentId) {
        if (incidentId == null || incidentId <= 0) {
            throw IncidentOpsException.validationError("incidentId is required and must be a positive integer.");
        }
    }

    private static String toLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static IncidentSummaryResponse toSummaryResponse(Incident incident, long diagnosticCount) {
        return new IncidentSummaryResponse(
                incident.getId(),
                incident.getTitle(),
                incident.getServiceName(),
                incident.getSeverity(),
                incident.getStatus(),
                incident.getErrorCode(),
                sortedTags(incident),
                diagnosticCount,
                incident.getCreatedAt(),
                incident.getUpdatedAt()
        );
    }

    private static IncidentDetailResponse toDetailResponse(Incident incident, List<DiagnosticEntry> diagnostics) {
        List<DiagnosticEntryResponse> entryResponses = diagnostics.stream()
                .map(IncidentService::toDiagnosticResponse)
                .toList();

        List<String> ruledOutActions = diagnostics.stream()
                .filter(entry -> entry.getResult() == DiagnosticResult.RULED_OUT)
                .map(DiagnosticEntry::getActionTaken)
                .distinct()
                .toList();

        return new IncidentDetailResponse(
                incident.getId(),
                incident.getTitle(),
                incident.getDescription(),
                incident.getServiceName(),
                incident.getSeverity(),
                incident.getStatus(),
                incident.getErrorCode(),
                sortedTags(incident),
                incident.getRootCause(),
                incident.getResolutionSummary(),
                incident.getCreatedAt(),
                incident.getUpdatedAt(),
                incident.getResolvedAt(),
                ruledOutActions,
                entryResponses
        );
    }

    private static DiagnosticEntryResponse toDiagnosticResponse(DiagnosticEntry entry) {
        return new DiagnosticEntryResponse(
                entry.getId(),
                entry.getHypothesis(),
                entry.getActionTaken(),
                entry.getResult(),
                entry.getEvidence(),
                entry.getCreatedAt()
        );
    }

    private static ResolvedIncidentSearchItem toResolvedSearchItem(Incident incident, int score) {
        return new ResolvedIncidentSearchItem(
                incident.getId(),
                incident.getTitle(),
                incident.getServiceName(),
                incident.getSeverity(),
                incident.getErrorCode(),
                sortedTags(incident),
                incident.getRootCause(),
                incident.getResolutionSummary(),
                incident.getResolvedAt(),
                score
        );
    }

    private static List<String> sortedTags(Incident incident) {
        return incident.getTags().stream()
                .sorted()
                .toList();
    }
}
