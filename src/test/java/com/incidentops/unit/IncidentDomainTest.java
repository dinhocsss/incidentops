package com.incidentops.unit;

import com.incidentops.domain.DiagnosticEntry;
import com.incidentops.domain.DiagnosticResult;
import com.incidentops.domain.ErrorCode;
import com.incidentops.domain.Incident;
import com.incidentops.domain.IncidentOpsException;
import com.incidentops.domain.IncidentSeverity;
import com.incidentops.domain.IncidentStatus;
import com.incidentops.service.IncidentService;
import com.incidentops.service.TextNormalizer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IncidentDomainTest {

    private static final Instant T1 = Instant.parse("2026-12-12T18:00:00Z");
    private static final Instant T2 = Instant.parse("2026-12-12T18:05:00Z");
    private static final Instant T3 = Instant.parse("2026-12-12T18:10:00Z");
    private static final Instant T4 = Instant.parse("2026-12-12T18:20:00Z");

    @Test
    void newIncidentStartsOpenWithTrimmedFieldsAndNormalizedTags() {
        Incident incident = Incident.create(
                "  Falha ao processar pedidos  ",
                "  Timeout de conexão no checkout  ",
                "  order-service  ",
                IncidentSeverity.CRITICAL,
                "  SQLTransientConnectionException  ",
                Arrays.asList(" Database ", "HIKARI", "", "   ", null, "database", "Timeout"),
                T1
        );

        assertThat(incident.getTitle()).isEqualTo("Falha ao processar pedidos");
        assertThat(incident.getDescription()).isEqualTo("Timeout de conexão no checkout");
        assertThat(incident.getServiceName()).isEqualTo("order-service");
        assertThat(incident.getSeverity()).isEqualTo(IncidentSeverity.CRITICAL);
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.OPEN);
        assertThat(incident.getErrorCode()).isEqualTo("SQLTransientConnectionException");
        assertThat(incident.getTags()).containsExactlyInAnyOrder("database", "hikari", "timeout");
        assertThat(incident.getRootCause()).isNull();
        assertThat(incident.getResolutionSummary()).isNull();
        assertThat(incident.getCreatedAt()).isEqualTo(T1);
        assertThat(incident.getUpdatedAt()).isEqualTo(T1);
        assertThat(incident.getResolvedAt()).isNull();
    }

    @Test
    void blankOptionalErrorCodeBecomesNull() {
        Incident incident = Incident.create(
                "Title",
                "Description",
                "billing-service",
                IncidentSeverity.LOW,
                "   ",
                null,
                T1
        );

        assertThat(incident.getErrorCode()).isNull();
        assertThat(incident.getTags()).isEmpty();
    }

    @Test
    void createIncidentValidatesRequiredFieldsAndLengthLimits() {
        assertThatThrownBy(() -> Incident.create(" ", "desc", "svc", IncidentSeverity.HIGH, null, null, T1))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> Incident.create("title", "", "svc", IncidentSeverity.HIGH, null, null, T1))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> Incident.create("title", "desc", null, IncidentSeverity.HIGH, null, null, T1))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> Incident.create("title", "desc", "svc", null, null, null, T1))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        String tooLongTitle = "x".repeat(Incident.MAX_TITLE_LENGTH + 1);
        assertThatThrownBy(() -> Incident.create(tooLongTitle, "desc", "svc", IncidentSeverity.LOW, null, null, T1))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void stateMachineTransitionsOpenToInvestigatingToResolvedAndBlocksPostResolvedMutations() {
        Incident incident = Incident.create(
                "Checkout timeout",
                "Intermittent 504 on checkout",
                "order-service",
                IncidentSeverity.HIGH,
                "HTTP_504",
                List.of("timeout"),
                T1
        );

        boolean firstTransition = incident.registerDiagnosticActivity(T2);
        assertThat(firstTransition).isTrue();
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.INVESTIGATING);
        assertThat(incident.getUpdatedAt()).isEqualTo(T2);

        boolean secondTransition = incident.registerDiagnosticActivity(T3);
        assertThat(secondTransition).isFalse();
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.INVESTIGATING);
        assertThat(incident.getUpdatedAt()).isEqualTo(T3);

        incident.resolve("  Query sem índice  ", "  Índice composto criado  ", T4);
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.RESOLVED);
        assertThat(incident.getRootCause()).isEqualTo("Query sem índice");
        assertThat(incident.getResolutionSummary()).isEqualTo("Índice composto criado");
        assertThat(incident.getResolvedAt()).isEqualTo(T4);
        assertThat(incident.getUpdatedAt()).isEqualTo(T4);

        assertThatThrownBy(() -> incident.registerDiagnosticActivity(T4.plusSeconds(10)))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INCIDENT_ALREADY_RESOLVED);

        assertThatThrownBy(() -> incident.resolve("another cause", "another summary", T4.plusSeconds(20)))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INCIDENT_ALREADY_RESOLVED);
    }

    @Test
    void incidentCanResolveDirectlyFromOpenAndValidatesRootCauseAndResolutionSummary() {
        Incident incident = Incident.create(
                "Token expired",
                "401 across auth endpoints",
                "auth-service",
                IncidentSeverity.MEDIUM,
                "HTTP_401",
                List.of("jwt"),
                T1
        );

        assertThatThrownBy(() -> incident.resolve("  ", "Valid summary", T2))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.OPEN);

        assertThatThrownBy(() -> incident.resolve("Valid root cause", null, T2))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.OPEN);

        incident.resolve("Clock skew on node-2", "Synchronized NTP daemon", T2);
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.RESOLVED);
        assertThat(incident.getResolvedAt()).isEqualTo(T2);
    }

    @Test
    void enumParsingIsCaseInsensitiveAndRejectsInvalidValues() {
        assertThat(IncidentSeverity.parse(" critical ")).isEqualTo(IncidentSeverity.CRITICAL);
        assertThat(IncidentSeverity.parse("HiGh")).isEqualTo(IncidentSeverity.HIGH);
        assertThat(DiagnosticResult.parse(" ruled_out ")).isEqualTo(DiagnosticResult.RULED_OUT);
        assertThat(DiagnosticResult.parse("Confirmed")).isEqualTo(DiagnosticResult.CONFIRMED);

        assertThatThrownBy(() -> IncidentSeverity.parse("URGENT"))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> DiagnosticResult.parse("MAYBE"))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void diagnosticEntryCreationTrimsAndValidatesFields() {
        Incident incident = Incident.create(
                "DB error",
                "Pool exhausted",
                "order-service",
                IncidentSeverity.CRITICAL,
                null,
                null,
                T1
        );

        DiagnosticEntry entry = DiagnosticEntry.create(
                incident,
                "  CPU saturation  ",
                "  Check CPU metrics  ",
                "check cpu metrics",
                DiagnosticResult.RULED_OUT,
                "   ",
                T2
        );

        assertThat(entry.getHypothesis()).isEqualTo("CPU saturation");
        assertThat(entry.getActionTaken()).isEqualTo("Check CPU metrics");
        assertThat(entry.getNormalizedAction()).isEqualTo("check cpu metrics");
        assertThat(entry.getEvidence()).isNull();

        assertThatThrownBy(() -> DiagnosticEntry.create(
                incident, " ", "action", "action", DiagnosticResult.CONFIRMED, null, T2))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void formattedErrorMessageContainsBracketedErrorCode() {
        IncidentOpsException ex = IncidentOpsException.incidentNotFound(42L);

        assertThat(ex.toFormattedMessage()).startsWith("[INCIDENT_NOT_FOUND] ");
        assertThat(ex.toFormattedMessage()).contains("42");
    }

    @Test
    void validateLimitEnforcesDefaultAndGlobalBounds() {
        assertThat(IncidentService.validateLimit(null, 5)).isEqualTo(5);
        assertThat(IncidentService.validateLimit(1, 5)).isEqualTo(1);
        assertThat(IncidentService.validateLimit(20, 5)).isEqualTo(20);

        assertThatThrownBy(() -> IncidentService.validateLimit(0, 5))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> IncidentService.validateLimit(21, 5))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void scoreResolvedIncidentAppliesDeterministicCategoryWeights() {
        Incident incident = Incident.create(
                "Timeout no checkout",
                "Falha de timeout durante pico",
                "order-service",
                IncidentSeverity.HIGH,
                "HIKARI_TIMEOUT",
                List.of("hikari", "timeout-db", "timeout-app"),
                T1
        );
        incident.resolve(
                "Pool Hikari esgotado por query lenta",
                "Ajustado timeout do pool e índice criado",
                T2
        );

        // token "hikari": errorCode(+30) + tags(+15) + rootCause(+10) = 55
        // token "timeout": errorCode(+30) + title(+15) + tags(+15 once) + resolutionSummary(+10) + description(+5) = 75
        // total = 130
        List<String> tokens = TextNormalizer.tokenize("hikari timeout hikari");
        int score = IncidentService.scoreResolvedIncident(incident, tokens);

        assertThat(score).isEqualTo(130);
    }
}
