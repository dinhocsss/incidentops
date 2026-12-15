package com.incidentops.integration;

import com.incidentops.domain.DiagnosticResult;
import com.incidentops.domain.ErrorCode;
import com.incidentops.domain.Incident;
import com.incidentops.domain.IncidentOpsException;
import com.incidentops.domain.IncidentSeverity;
import com.incidentops.domain.IncidentStatus;
import com.incidentops.repository.DiagnosticEntryRepository;
import com.incidentops.repository.IncidentRepository;
import com.incidentops.service.IncidentModels.IncidentDetailResponse;
import com.incidentops.service.IncidentModels.IncidentSummaryResponse;
import com.incidentops.service.IncidentModels.OpenIncidentsResponse;
import com.incidentops.service.IncidentModels.RecordDiagnosticResponse;
import com.incidentops.service.IncidentModels.ResolvedIncidentSearchItem;
import com.incidentops.service.IncidentModels.ResolvedIncidentSearchResponse;
import com.incidentops.service.IncidentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class IncidentServiceIntegrationTest {

    private static final Map<String, String> INITIAL_DATA_SNAPSHOT = snapshotDataDirectory();

    @Autowired
    private IncidentService incidentService;

    @Autowired
    private IncidentRepository incidentRepository;

    @Autowired
    private DiagnosticEntryRepository diagnosticEntryRepository;

    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void cleanDatabase() {
        diagnosticEntryRepository.deleteAll();
        incidentRepository.deleteAll();
    }

    @Test
    void fullIncidentLifecycleDuplicateProtectionAndTerminalResolvedState() throws Exception {
        // 1. Create incident with mixed-case / duplicated / blank tags
        IncidentSummaryResponse created = incidentService.createIncident(
                "Falha ao processar pedidos",
                "Erros intermitentes de conexão ao banco no checkout.",
                "order-service",
                "critical",
                "SQLTransientConnectionException",
                List.of(" Database ", "HIKARI", "", "database", "Timeout")
        );

        assertThat(created.id()).isNotNull();
        assertThat(created.status()).isEqualTo(IncidentStatus.OPEN);
        assertThat(created.severity()).isEqualTo(IncidentSeverity.CRITICAL);
        assertThat(created.tags()).containsExactly("database", "hikari", "timeout");
        assertThat(created.diagnosticCount()).isZero();

        // 2. First diagnostic transitions OPEN -> INVESTIGATING
        RecordDiagnosticResponse firstDiag = incidentService.recordDiagnosticEntry(
                created.id(),
                "Saturação de CPU causando timeout",
                "Verificar uso de CPU (pod: order-service_1)",
                "ruled_out",
                "CPU média em 22% nos últimos 15 minutos",
                null
        );

        assertThat(firstDiag.incidentStatus()).isEqualTo(IncidentStatus.INVESTIGATING);
        assertThat(firstDiag.statusTransitioned()).isTrue();
        assertThat(firstDiag.entry().id()).isNotNull();
        assertThat(firstDiag.entry().result()).isEqualTo(DiagnosticResult.RULED_OUT);

        // 3. Equivalent normalized actionTaken with allowRepeat=false/null is blocked with [DUPLICATE_DIAGNOSTIC]
        assertThatThrownBy(() -> incidentService.recordDiagnosticEntry(
                created.id(),
                "Reverificando CPU",
                "  VERIFICAR uso de cpu pod order/service-1! ",
                "INCONCLUSIVE",
                null,
                false
        ))
                .isInstanceOf(IncidentOpsException.class)
                .satisfies(ex -> {
                    IncidentOpsException opsEx = (IncidentOpsException) ex;
                    assertThat(opsEx.getErrorCode()).isEqualTo(ErrorCode.DUPLICATE_DIAGNOSTIC);
                    assertThat(opsEx.getMessage())
                            .contains(String.valueOf(firstDiag.entry().id()))
                            .contains(firstDiag.entry().actionTaken())
                            .contains(DiagnosticResult.RULED_OUT.name())
                            .contains("allowRepeat=true");
                });

        // 4. Same normalized actionTaken with allowRepeat=true succeeds without status transition
        RecordDiagnosticResponse repeatedDiag = incidentService.recordDiagnosticEntry(
                created.id(),
                "Revalidar CPU sob novo pico de carga",
                "VERIFICAR uso de cpu pod order/service-1!",
                "INCONCLUSIVE",
                "Oscilação pontual sem correlação com erros",
                true
        );

        assertThat(repeatedDiag.incidentStatus()).isEqualTo(IncidentStatus.INVESTIGATING);
        assertThat(repeatedDiag.statusTransitioned()).isFalse();
        assertThat(repeatedDiag.entry().id()).isGreaterThan(firstDiag.entry().id());

        // 5. Subsequent duplicate without allowRepeat reports the MOST RECENT matching attempt
        assertThatThrownBy(() -> incidentService.recordDiagnosticEntry(
                created.id(),
                "Terceira tentativa",
                "verificar uso de cpu pod order-service 1",
                "RULED_OUT",
                null,
                null
        ))
                .isInstanceOf(IncidentOpsException.class)
                .satisfies(ex -> {
                    IncidentOpsException opsEx = (IncidentOpsException) ex;
                    assertThat(opsEx.getErrorCode()).isEqualTo(ErrorCode.DUPLICATE_DIAGNOSTIC);
                    assertThat(opsEx.getMessage())
                            .contains(String.valueOf(repeatedDiag.entry().id()))
                            .contains(repeatedDiag.entry().actionTaken())
                            .contains(DiagnosticResult.INCONCLUSIVE.name());
                });

        // 6. Distinct diagnostic entry confirming root cause
        RecordDiagnosticResponse confirmedDiag = incidentService.recordDiagnosticEntry(
                created.id(),
                "Esgotamento do pool HikariCP",
                "Consultar métricas activeConnections do HikariCP",
                "CONFIRMED",
                "active=20/20 e pending=38 threads aguardando conexão",
                false
        );
        assertThat(confirmedDiag.statusTransitioned()).isFalse();

        // 7. Get details outside any transaction (proves open-in-view=false safety)
        IncidentDetailResponse details = incidentService.getIncidentDetails(created.id());
        assertThat(details.status()).isEqualTo(IncidentStatus.INVESTIGATING);
        assertThat(details.tags()).containsExactly("database", "hikari", "timeout");
        assertThat(details.ruledOutActions()).containsExactly("Verificar uso de CPU (pod: order-service_1)");
        assertThat(details.diagnostics()).extracting(d -> d.id())
                .containsExactly(firstDiag.entry().id(), repeatedDiag.entry().id(), confirmedDiag.entry().id());

        // 8. List open incidents verifies batch diagnosticCount
        OpenIncidentsResponse openBeforeResolve = incidentService.listOpenIncidents(null, null, null);
        assertThat(openBeforeResolve.totalOpen()).isEqualTo(1);
        assertThat(openBeforeResolve.returned()).isEqualTo(1);
        assertThat(openBeforeResolve.incidents().getFirst().diagnosticCount()).isEqualTo(3L);
        assertThat(openBeforeResolve.incidents().getFirst().tags()).containsExactly("database", "hikari", "timeout");

        // 9. Resolve incident
        IncidentDetailResponse resolved = incidentService.resolveIncident(
                created.id(),
                "Query sem índice mantendo conexões abertas por 30s",
                "Índice composto criado em orders(customer_id, created_at) e timeout revisado"
        );
        assertThat(resolved.status()).isEqualTo(IncidentStatus.RESOLVED);
        assertThat(resolved.rootCause()).isEqualTo("Query sem índice mantendo conexões abertas por 30s");
        assertThat(resolved.resolutionSummary()).contains("Índice composto criado");
        assertThat(resolved.resolvedAt()).isNotNull();
        assertThat(resolved.diagnostics()).hasSize(3);

        // 10. Post-resolution writes fail deterministically with [INCIDENT_ALREADY_RESOLVED]
        assertThatThrownBy(() -> incidentService.recordDiagnosticEntry(
                created.id(),
                "Nova hipótese pós-resolução",
                "Verificar logs novamente",
                "INCONCLUSIVE",
                null,
                true
        ))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INCIDENT_ALREADY_RESOLVED);

        assertThatThrownBy(() -> incidentService.resolveIncident(
                created.id(),
                "Outra causa",
                "Outro resumo"
        ))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INCIDENT_ALREADY_RESOLVED);

        // 11. Resolved incident no longer appears in listOpenIncidents and ./data was never created or modified
        OpenIncidentsResponse openAfterResolve = incidentService.listOpenIncidents(null, null, null);
        assertThat(openAfterResolve.totalOpen()).isZero();
        assertThat(openAfterResolve.incidents()).isEmpty();
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).startsWith("jdbc:h2:mem:");
        }
        assertThat(snapshotDataDirectory()).isEqualTo(INITIAL_DATA_SNAPSHOT);
    }

    private static Map<String, String> snapshotDataDirectory() {
        Path dataDir = Path.of("data");
        if (!Files.exists(dataDir)) {
            return null;
        }
        Map<String, String> snapshot = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(dataDir)) {
            for (Path path : paths.toList()) {
                long size = Files.isRegularFile(path) ? Files.size(path) : -1L;
                snapshot.put(
                        dataDir.relativize(path).toString(),
                        Files.getLastModifiedTime(path).toInstant() + ":" + size
                );
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to snapshot ./data directory", ex);
        }
        return snapshot;
    }

    @Test
    void listOpenIncidentsOrdersBySeverityCaseThenCreatedAtDescThenIdDescWithBatchCounts() {
        Instant t1 = Instant.parse("2026-12-12T10:00:00Z");
        Instant t2 = Instant.parse("2026-12-12T11:00:00Z");

        Incident low = incidentRepository.save(Incident.create(
                "Low issue", "desc", "order-service", IncidentSeverity.LOW, null, List.of("low"), t2));
        Incident medium = incidentRepository.save(Incident.create(
                "Medium issue", "desc", "order-service", IncidentSeverity.MEDIUM, null, List.of("med"), t2));
        Incident highOlder = incidentRepository.save(Incident.create(
                "High older", "desc", "order-service", IncidentSeverity.HIGH, null, List.of("high"), t1));
        Incident highNewerFirst = incidentRepository.save(Incident.create(
                "High newer #1", "desc", "order-service", IncidentSeverity.HIGH, null, List.of("high"), t2));
        Incident highNewerSecond = incidentRepository.save(Incident.create(
                "High newer #2", "desc", "payment-service", IncidentSeverity.HIGH, null, List.of("high"), t2));
        Incident critical = incidentRepository.save(Incident.create(
                "Critical issue", "desc", "payment-service", IncidentSeverity.CRITICAL, "ERR_CRIT", List.of("crit", "db"), t1));

        Incident resolvedCritical = Incident.create(
                "Resolved critical", "desc", "payment-service", IncidentSeverity.CRITICAL, null, List.of("done"), t2);
        resolvedCritical.resolve("Known cause", "Fixed", t2.plusSeconds(60));
        incidentRepository.save(resolvedCritical);

        // Add diagnostics to verify batch GROUP BY count (and INVESTIGATING status remains in open list)
        incidentService.recordDiagnosticEntry(critical.getId(), "H1", "Action A", "INCONCLUSIVE", null, false);
        incidentService.recordDiagnosticEntry(critical.getId(), "H2", "Action B", "CONFIRMED", null, false);
        incidentService.recordDiagnosticEntry(medium.getId(), "H3", "Action A", "RULED_OUT", null, false);

        OpenIncidentsResponse allOpen = incidentService.listOpenIncidents(null, null, null);
        assertThat(allOpen.totalOpen()).isEqualTo(6);
        assertThat(allOpen.returned()).isEqualTo(6);
        assertThat(allOpen.incidents()).extracting(IncidentSummaryResponse::id)
                .containsExactly(
                        critical.getId(),
                        highNewerSecond.getId(),
                        highNewerFirst.getId(),
                        highOlder.getId(),
                        medium.getId(),
                        low.getId()
                );

        // Verify diagnostic counts from batch query and tags materialized outside tx
        assertThat(allOpen.incidents().get(0).diagnosticCount()).isEqualTo(2L);
        assertThat(allOpen.incidents().get(0).status()).isEqualTo(IncidentStatus.INVESTIGATING);
        assertThat(allOpen.incidents().get(0).tags()).containsExactly("crit", "db");
        assertThat(allOpen.incidents().get(1).diagnosticCount()).isZero();
        assertThat(allOpen.incidents().get(4).diagnosticCount()).isEqualTo(1L);

        // Verify limit pagination reports totalOpen accurately
        OpenIncidentsResponse limited = incidentService.listOpenIncidents(null, null, 2);
        assertThat(limited.totalOpen()).isEqualTo(6);
        assertThat(limited.returned()).isEqualTo(2);
        assertThat(limited.incidents()).extracting(IncidentSummaryResponse::id)
                .containsExactly(critical.getId(), highNewerSecond.getId());

        // Verify case-insensitive serviceName and severity filters
        OpenIncidentsResponse filtered = incidentService.listOpenIncidents("ORDER-SERVICE", "high", 10);
        assertThat(filtered.totalOpen()).isEqualTo(2);
        assertThat(filtered.returned()).isEqualTo(2);
        assertThat(filtered.incidents()).extracting(IncidentSummaryResponse::id)
                .containsExactly(highNewerFirst.getId(), highOlder.getId());
    }

    @Test
    void searchResolvedIncidentsExcludesOpenAppliesEliminatoryFiltersAndScoresDeterministically() {
        Instant t1 = Instant.parse("2026-12-10T10:00:00Z");
        Instant t2 = Instant.parse("2026-12-11T10:00:00Z");
        Instant t3 = Instant.parse("2026-12-12T10:00:00Z");

        // Open incident that would match query strongly, must NEVER be returned
        incidentRepository.save(Incident.create(
                "Hikari pool exhausted in checkout",
                "SQLTransientConnectionException timeout",
                "order-service",
                IncidentSeverity.CRITICAL,
                "SQLTransientConnectionException",
                List.of("database", "hikari"),
                t3
        ));

        // Resolved #1: strong match on errorCode + title + tags + rootCause + resolutionSummary
        Incident r1 = Incident.create(
                "Hikari pool timeout no checkout",
                "Erros sob pico",
                "order-service",
                IncidentSeverity.HIGH,
                "HIKARI_POOL_EXHAUSTED",
                List.of("database", "hikari"),
                t1
        );
        r1.resolve("Pool Hikari esgotado", "Aumentado pool e índice criado", t1.plusSeconds(600));
        r1 = incidentRepository.save(r1);

        // Resolved #2: weaker match (only description/resolution mentions hikari), newer resolvedAt
        Incident r2 = Incident.create(
                "Latência no checkout",
                "Conexões hikari lentas durante batch",
                "order-service",
                IncidentSeverity.MEDIUM,
                "DB_SLOW_QUERY",
                List.of("database", "batch"),
                t2
        );
        r2.resolve("Batch sem throttle", "Limitado paralelismo do batch", t2.plusSeconds(600));
        r2 = incidentRepository.save(r2);

        // Resolved #3: different service, same tag "database", newest resolvedAt
        Incident r3 = Incident.create(
                "Falha de token JWT",
                "Retornando 401 no gateway",
                "auth-service",
                IncidentSeverity.HIGH,
                "HTTP_401",
                List.of("jwt", "auth"),
                t3
        );
        r3.resolve("Clock skew entre pods", "NTP sincronizado", t3.plusSeconds(600));
        r3 = incidentRepository.save(r3);

        // 1. No query -> all 3 resolved with score=0 sorted by resolvedAt DESC
        ResolvedIncidentSearchResponse allResolved = incidentService.searchResolvedIncidents(
                null, null, null, null, null);
        assertThat(allResolved.totalMatched()).isEqualTo(3);
        assertThat(allResolved.returned()).isEqualTo(3);
        assertThat(allResolved.results()).extracting(ResolvedIncidentSearchItem::id)
                .containsExactly(r3.getId(), r2.getId(), r1.getId());
        assertThat(allResolved.results()).allSatisfy(item -> assertThat(item.score()).isZero());

        // 2. Query "hikari" -> r1 outscores r2; r3 excluded (score=0); OPEN incident excluded
        ResolvedIncidentSearchResponse byQuery = incidentService.searchResolvedIncidents(
                "hikari", null, null, null, 5);
        assertThat(byQuery.totalMatched()).isEqualTo(2);
        assertThat(byQuery.returned()).isEqualTo(2);
        assertThat(byQuery.results()).extracting(ResolvedIncidentSearchItem::id)
                .containsExactly(r1.getId(), r2.getId());
        // r1: errorCode(+30) + title(+15) + tags(+15) + rootCause(+10) = 70
        // r2: description(+5) = 5
        assertThat(byQuery.results().get(0).score()).isEqualTo(70);
        assertThat(byQuery.results().get(1).score()).isEqualTo(5);

        // 3. Eliminatory case-insensitive filters: serviceName + tag preserve ALL tags on returned item
        ResolvedIncidentSearchResponse filteredByTag = incidentService.searchResolvedIncidents(
                null, "ORDER-SERVICE", null, "HIKARI", 5);
        assertThat(filteredByTag.totalMatched()).isEqualTo(1);
        assertThat(filteredByTag.results().getFirst().id()).isEqualTo(r1.getId());
        assertThat(filteredByTag.results().getFirst().tags()).containsExactly("database", "hikari");

        // 4. Eliminatory errorCode filter + limit
        ResolvedIncidentSearchResponse filteredByError = incidentService.searchResolvedIncidents(
                null, null, "http_401", null, 1);
        assertThat(filteredByError.totalMatched()).isEqualTo(1);
        assertThat(filteredByError.returned()).isEqualTo(1);
        assertThat(filteredByError.results().getFirst().id()).isEqualTo(r3.getId());
    }

    @Test
    void serviceValidatesNotFoundAndInvalidParametersDeterministically() {
        assertThatThrownBy(() -> incidentService.getIncidentDetails(999L))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INCIDENT_NOT_FOUND);

        assertThatThrownBy(() -> incidentService.getIncidentDetails(0L))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> incidentService.listOpenIncidents(null, null, 25))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> incidentService.searchResolvedIncidents("timeout", null, null, null, 0))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        IncidentSummaryResponse created = incidentService.createIncident(
                "Sample", "Desc", "svc", "LOW", null, null);

        assertThatThrownBy(() -> incidentService.recordDiagnosticEntry(
                created.id(), "Hypothesis", "---...", "INCONCLUSIVE", null, false))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }
}
