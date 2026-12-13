package com.incidentops.unit;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.incidentops.config.RunbookProperties;
import com.incidentops.domain.ErrorCode;
import com.incidentops.domain.IncidentOpsException;
import com.incidentops.service.RunbookDocument;
import com.incidentops.service.RunbookParser;
import com.incidentops.service.RunbookSearchResult;
import com.incidentops.service.RunbookSearchResult.RunbookSearchItem;
import com.incidentops.service.RunbookService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunbookServiceTest {

    private final RunbookParser parser = new RunbookParser();

    @Test
    void searchWithoutCriteriaReturnsAllValidRunbooksWithScoreZeroOrderedByIdAndRespectsLimit(@TempDir Path tempDir)
            throws IOException {
        writeRunbook(tempDir, "zeta-runbook.md", "Zeta", "Resumo zeta", List.of(), List.of(), List.of(), "Corpo");
        writeRunbook(tempDir, "alpha-runbook.md", "Alpha", "Resumo alpha", List.of(), List.of(), List.of(), "Corpo");
        writeRunbook(tempDir, "beta-runbook.md", "Beta", "Resumo beta", List.of(), List.of(), List.of(), "Corpo");

        RunbookService service = new RunbookService(new RunbookProperties(tempDir.toString()), parser);

        RunbookSearchResult all = service.searchRunbooks(null, "  ", "", null);
        assertThat(all.totalMatched()).isEqualTo(3);
        assertThat(all.returned()).isEqualTo(3);
        assertThat(all.results())
                .extracting(RunbookSearchItem::runbookId)
                .containsExactly("alpha-runbook", "beta-runbook", "zeta-runbook");
        assertThat(all.results())
                .extracting(RunbookSearchItem::score)
                .containsOnly(0);

        RunbookSearchResult limited = service.searchRunbooks(null, null, null, 2);
        assertThat(limited.totalMatched()).isEqualTo(3);
        assertThat(limited.returned()).isEqualTo(2);
        assertThat(limited.results())
                .extracting(RunbookSearchItem::runbookId)
                .containsExactly("alpha-runbook", "beta-runbook");
    }

    @Test
    void scoresDeterministicallyAccordingToSpecWeightsAndTieBreaksByRunbookId(@TempDir Path tempDir)
            throws IOException {
        writeRunbook(
                tempDir,
                "hikari-pool-exhausted.md",
                "HikariCP Connection Pool Exhausted",
                "Timeout ao adquirir conexão no pool HikariCP.",
                List.of("order-service", "payment-service"),
                List.of("SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED"),
                List.of("database", "hikari", "timeout"),
                "# Sintomas\nPool HikariCP sem conexões disponíveis com timeout."
        );
        writeRunbook(
                tempDir,
                "b-timeout-generic.md",
                "Generic Timeout",
                "Resumo genérico.",
                List.of("other-service"),
                List.of("CUSTOM_TIMEOUT"),
                List.of("network"),
                "# Corpo\nApenas um detalhe."
        );
        writeRunbook(
                tempDir,
                "a-timeout-generic.md",
                "Generic Timeout",
                "Resumo genérico.",
                List.of("other-service"),
                List.of("CUSTOM_TIMEOUT"),
                List.of("network"),
                "# Corpo\nApenas um detalhe."
        );

        RunbookService service = new RunbookService(new RunbookProperties(tempDir.toString()), parser);

        // Exact errorCode (+50) + exact serviceName (+30) = 80
        RunbookSearchResult exactBoosts = service.searchRunbooks(
                null, "ORDER-SERVICE", "sqltransientconnectionexception", null);
        assertThat(exactBoosts.results()).hasSize(1);
        assertThat(exactBoosts.results().get(0).runbookId()).isEqualTo("hikari-pool-exhausted");
        assertThat(exactBoosts.results().get(0).score()).isEqualTo(80);

        // Substring errorCode (+25)
        RunbookSearchResult substringErrorCode = service.searchRunbooks(null, null, "SQLTransient", null);
        assertThat(substringErrorCode.results()).hasSize(1);
        assertThat(substringErrorCode.results().get(0).score()).isEqualTo(25);

        // Query token "hikari" (repeated in query -> deduplicated):
        // title (+15) + tags (+15) + errorCodes (+15) + summary/content once (+5) = 50
        RunbookSearchResult singleToken = service.searchRunbooks("hikari HIKARI!", null, null, null);
        assertThat(singleToken.results()).hasSize(1);
        assertThat(singleToken.results().get(0).score()).isEqualTo(50);

        // Tie-breaker: a-timeout-generic and b-timeout-generic both have "timeout" in title (+15) + errorCodes (+15) = 30
        RunbookSearchResult tieResult = service.searchRunbooks("timeout", null, null, null);
        assertThat(tieResult.results())
                .extracting(RunbookSearchItem::runbookId)
                .containsExactly("a-timeout-generic", "b-timeout-generic", "hikari-pool-exhausted");
        // a-timeout-generic & b-timeout-generic: title(+15) + errorCodes(+15) = 30
        // hikari-pool-exhausted: tags(+15) + summary/content(+5) = 20
        assertThat(tieResult.results())
                .extracting(RunbookSearchItem::score)
                .containsExactly(30, 30, 20);
    }

    @Test
    void serviceNameAndErrorCodeActAsBoostNotEliminatoryFilter(@TempDir Path tempDir) throws IOException {
        writeRunbook(
                tempDir,
                "boosted-runbook.md",
                "Timeout Handler",
                "Mitigação para timeouts em checkout.",
                List.of("payment-service"),
                List.of("HTTP_504"),
                List.of("timeout"),
                "# Sintomas\nTimeout em downstream."
        );
        writeRunbook(
                tempDir,
                "unboosted-runbook.md",
                "Timeout Handler",
                "Mitigação para timeouts em checkout.",
                List.of("catalog-service"),
                List.of("OTHER_ERR"),
                List.of("timeout"),
                "# Sintomas\nTimeout em outro serviço."
        );

        RunbookService service = new RunbookService(new RunbookProperties(tempDir.toString()), parser);

        RunbookSearchResult result = service.searchRunbooks("timeout", "payment-service", "HTTP_504", null);

        assertThat(result.totalMatched()).isEqualTo(2);
        assertThat(result.results())
                .extracting(RunbookSearchItem::runbookId)
                .containsExactly("boosted-runbook", "unboosted-runbook");
        // unboosted: title(+15) + tags(+15) + summary/content(+5) = 35
        // boosted: 35 + service(+30) + errorCode(+50) = 115
        assertThat(result.results())
                .extracting(RunbookSearchItem::score)
                .containsExactly(115, 35);
    }

    @Test
    void validatesLimitRangeBetweenOneAndTwenty(@TempDir Path tempDir) {
        RunbookService service = new RunbookService(new RunbookProperties(tempDir.toString()), parser);

        assertThatThrownBy(() -> service.searchRunbooks(null, null, null, 0))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> service.searchRunbooks(null, null, null, -5))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> service.searchRunbooks(null, null, null, 21))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void getRunbookReturnsFullDocumentAndReadsDirectlyFromDiskWithoutStaleCache(@TempDir Path tempDir)
            throws IOException {
        RunbookService service = new RunbookService(new RunbookProperties(tempDir.toString()), parser);

        assertThat(service.searchRunbooks(null, null, null, null).results()).isEmpty();

        writeRunbook(
                tempDir,
                "live-reload.md",
                "Versão 1",
                "Resumo inicial",
                List.of("order-service"),
                List.of("ERR_1"),
                List.of("live"),
                "# Corpo V1"
        );

        assertThat(service.searchRunbooks(null, null, null, null).results())
                .extracting(RunbookSearchItem::runbookId)
                .containsExactly("live-reload");
        assertThat(service.getRunbook("live-reload").content()).isEqualTo("# Corpo V1");

        // Update file on disk and verify next call sees updated content immediately
        writeRunbook(
                tempDir,
                "live-reload.md",
                "Versão 2",
                "Resumo atualizado",
                List.of("order-service"),
                List.of("ERR_2"),
                List.of("live"),
                "# Corpo V2"
        );

        RunbookDocument updated = service.getRunbook("live-reload");
        assertThat(updated.title()).isEqualTo("Versão 2");
        assertThat(updated.content()).isEqualTo("# Corpo V2");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "../secret",
            "..\\secret",
            "nested/runbook",
            "nested\\runbook",
            "Upper-Case",
            "bad_underscore",
            "bad space",
            "valid.md",
            ""
    })
    void getRunbookRejectsInvalidIdAndPathTraversalWithValidationError(String invalidId, @TempDir Path tempDir)
            throws IOException {
        Path nestedDir = Files.createDirectory(tempDir.resolve("runbooks"));
        // Even if a file exists outside the runbooks directory, traversal must be blocked with VALIDATION_ERROR
        writeRunbook(tempDir, "secret.md", "Secret", "Fora da pasta", List.of(), List.of(), List.of(), "Secreto");

        RunbookService service = new RunbookService(new RunbookProperties(nestedDir.toString()), parser);

        assertThatThrownBy(() -> service.getRunbook(invalidId))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void getRunbookRejectsNullIdWithValidationErrorAndMissingOrCorruptedWithNotFound(@TempDir Path tempDir)
            throws IOException {
        Files.writeString(tempDir.resolve("corrupted.md"), "# Sem frontmatter", StandardCharsets.UTF_8);
        RunbookService service = new RunbookService(new RunbookProperties(tempDir.toString()), parser);

        assertThatThrownBy(() -> service.getRunbook(null))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> service.getRunbook("does-not-exist"))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.RUNBOOK_NOT_FOUND);

        assertThatThrownBy(() -> service.getRunbook("corrupted"))
                .isInstanceOf(IncidentOpsException.class)
                .extracting(ex -> ((IncidentOpsException) ex).getErrorCode())
                .isEqualTo(ErrorCode.RUNBOOK_NOT_FOUND);
    }

    @Test
    void ignoresMalformedAndInvalidFilesWithWarnLogsAndDoesNotTraverseSubdirectories(@TempDir Path tempDir)
            throws IOException {
        writeRunbook(
                tempDir,
                "valid-one.md",
                "Valid Runbook",
                "Resumo válido",
                List.of("order-service"),
                List.of("ERR_OK"),
                List.of("ok"),
                "# Corpo válido"
        );
        Files.writeString(tempDir.resolve("no-frontmatter.md"), "# Sem frontmatter", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("bad-yaml.md"), "---\ntitle: \"unclosed\n---\n# Body", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("Invalid_Name.md"), "---\ntitle: X\nsummary: Y\n---\n# Body",
                StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("notes.txt"), "Arquivo ignorado por não ser markdown",
                StandardCharsets.UTF_8);

        Path subDir = Files.createDirectory(tempDir.resolve("nested"));
        writeRunbook(
                subDir,
                "nested-runbook.md",
                "Nested",
                "Não deve ser carregado",
                List.of(),
                List.of(),
                List.of(),
                "# Corpo"
        );

        Logger serviceLogger = (Logger) LoggerFactory.getLogger(RunbookService.class);
        ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
        listAppender.start();
        serviceLogger.addAppender(listAppender);

        try {
            RunbookService service = new RunbookService(new RunbookProperties(tempDir.toString()), parser);
            RunbookSearchResult result = service.searchRunbooks(null, null, null, null);

            assertThat(result.totalMatched()).isEqualTo(1);
            assertThat(result.results())
                    .extracting(RunbookSearchItem::runbookId)
                    .containsExactly("valid-one");

            List<String> warnMessages = listAppender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN)
                    .map(ILoggingEvent::getFormattedMessage)
                    .toList();

            assertThat(warnMessages).anyMatch(msg -> msg.contains("no-frontmatter.md"));
            assertThat(warnMessages).anyMatch(msg -> msg.contains("bad-yaml.md"));
            assertThat(warnMessages).anyMatch(msg -> msg.contains("Invalid_Name.md"));
        } finally {
            serviceLogger.detachAppender(listAppender);
            listAppender.stop();
        }
    }

    @Test
    void returnsEmptyResultsWithoutThrowingWhenDirectoryDoesNotExist(@TempDir Path tempDir) {
        Path missingDir = tempDir.resolve("non-existent-runbooks");
        RunbookService service = new RunbookService(new RunbookProperties(missingDir.toString()), parser);

        RunbookSearchResult result = service.searchRunbooks("hikari", null, null, null);
        assertThat(result.totalMatched()).isZero();
        assertThat(result.returned()).isZero();
        assertThat(result.results()).isEmpty();
    }

    @Test
    void searchesRealInitialRunbooksDeterministically() {
        RunbookService service = new RunbookService(new RunbookProperties(RunbookProperties.DEFAULT_DIR), parser);

        RunbookSearchResult all = service.searchRunbooks(null, null, null, 10);
        assertThat(all.totalMatched()).isEqualTo(4);
        assertThat(all.results())
                .extracting(RunbookSearchItem::runbookId)
                .containsExactly(
                        "downstream-timeout-circuit-breaker",
                        "hikari-pool-exhausted",
                        "jvm-oom-heap",
                        "jwt-auth-401"
                );

        RunbookSearchResult hikariMatch = service.searchRunbooks(
                "connection pool timeout", "order-service", "SQLTransientConnectionException", 5);
        assertThat(hikariMatch.results()).isNotEmpty();
        assertThat(hikariMatch.results().get(0).runbookId()).isEqualTo("hikari-pool-exhausted");
    }

    private static void writeRunbook(
            Path dir,
            String fileName,
            String title,
            String summary,
            List<String> services,
            List<String> errorCodes,
            List<String> tags,
            String body
    ) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("title: \"").append(title).append("\"\n");
        sb.append("summary: \"").append(summary).append("\"\n");
        sb.append("services: ").append(toYamlList(services)).append("\n");
        sb.append("errorCodes: ").append(toYamlList(errorCodes)).append("\n");
        sb.append("tags: ").append(toYamlList(tags)).append("\n");
        sb.append("---\n");
        sb.append(body).append("\n");
        Files.writeString(dir.resolve(fileName), sb.toString(), StandardCharsets.UTF_8);
    }

    private static String toYamlList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        return "[" + String.join(", ", values.stream().map(v -> "\"" + v + "\"").toList()) + "]";
    }
}
