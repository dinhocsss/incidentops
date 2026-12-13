package com.incidentops.unit;

import com.incidentops.service.RunbookDocument;
import com.incidentops.service.RunbookParser;
import com.incidentops.service.RunbookParser.RunbookParseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunbookParserTest {

    private final RunbookParser parser = new RunbookParser();

    @Test
    void parsesValidFrontmatterWithLfAndPreservesHorizontalRulesInBody() {
        String markdown = """
                ---
                title: "HikariCP Connection Pool Exhausted"
                services: ["order-service", "payment-service", "order-service"]
                errorCodes: ["SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED"]
                tags: ["database", "hikari", "timeout"]
                summary: "Diagnóstico e mitigação para esgotamento do pool."
                ---

                # Sintomas
                Timeout ao adquirir conexão.

                ---

                # Mitigação
                Verificar queries lentas.
                """;

        RunbookDocument doc = parser.parse("hikari-pool-exhausted", markdown);

        assertThat(doc.runbookId()).isEqualTo("hikari-pool-exhausted");
        assertThat(doc.title()).isEqualTo("HikariCP Connection Pool Exhausted");
        assertThat(doc.summary()).isEqualTo("Diagnóstico e mitigação para esgotamento do pool.");
        assertThat(doc.services()).containsExactly("order-service", "payment-service");
        assertThat(doc.errorCodes()).containsExactly("SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED");
        assertThat(doc.tags()).containsExactly("database", "hikari", "timeout");
        assertThat(doc.content()).startsWith("# Sintomas\nTimeout ao adquirir conexão.");
        assertThat(doc.content()).contains("\n---\n");
        assertThat(doc.content()).endsWith("# Mitigação\nVerificar queries lentas.");
    }

    @Test
    void parsesValidFrontmatterWithCrlfAndUtf8Bom() {
        String crlfMarkdown = "\uFEFF---\r\n"
                + "title: \"JWT Auth 401\"\r\n"
                + "services: [\"auth-service\"]\r\n"
                + "errorCodes: [\"HTTP_401\", \"JWT_EXPIRED\"]\r\n"
                + "tags: [\"auth\", \"jwt\"]\r\n"
                + "summary: \"Triagem de falhas 401.\"\r\n"
                + "---\r\n"
                + "# Sintomas\r\n"
                + "Erro 401 em rotas autenticadas.\r\n";

        RunbookDocument doc = parser.parse("jwt-auth-401", crlfMarkdown);

        assertThat(doc.runbookId()).isEqualTo("jwt-auth-401");
        assertThat(doc.title()).isEqualTo("JWT Auth 401");
        assertThat(doc.summary()).isEqualTo("Triagem de falhas 401.");
        assertThat(doc.services()).containsExactly("auth-service");
        assertThat(doc.errorCodes()).containsExactly("HTTP_401", "JWT_EXPIRED");
        assertThat(doc.tags()).containsExactly("auth", "jwt");
        assertThat(doc.content()).isEqualTo("# Sintomas\nErro 401 em rotas autenticadas.");
    }

    @Test
    void treatsServicesErrorCodesAndTagsAsOptional() {
        String markdown = """
                ---
                title: "Generic Runbook"
                summary: "Resumo mínimo sem listas opcionais."
                ---
                # Passos
                Verificar logs.
                """;

        RunbookDocument doc = parser.parse("generic-runbook", markdown);

        assertThat(doc.title()).isEqualTo("Generic Runbook");
        assertThat(doc.summary()).isEqualTo("Resumo mínimo sem listas opcionais.");
        assertThat(doc.services()).isEmpty();
        assertThat(doc.errorCodes()).isEmpty();
        assertThat(doc.tags()).isEmpty();
        assertThat(doc.content()).isEqualTo("# Passos\nVerificar logs.");
    }

    @Test
    void rejectsMissingRequiredTitleOrSummary() {
        String missingTitle = """
                ---
                summary: "Tem resumo mas não tem título."
                ---
                # Corpo
                """;

        String blankSummary = """
                ---
                title: "Tem título"
                summary: "   "
                ---
                # Corpo
                """;

        assertThatThrownBy(() -> parser.parse("no-title", missingTitle))
                .isInstanceOf(RunbookParseException.class)
                .hasMessageContaining("title");

        assertThatThrownBy(() -> parser.parse("blank-summary", blankSummary))
                .isInstanceOf(RunbookParseException.class)
                .hasMessageContaining("summary");
    }

    @Test
    void rejectsMissingOrUnclosedFrontmatter() {
        assertThatThrownBy(() -> parser.parse("no-frontmatter", "# Apenas Markdown\nSem frontmatter."))
                .isInstanceOf(RunbookParseException.class);

        String unclosed = """
                ---
                title: "Sem fechamento"
                summary: "Faltou delimitador final"
                # Corpo
                """;
        assertThatThrownBy(() -> parser.parse("unclosed", unclosed))
                .isInstanceOf(RunbookParseException.class)
                .hasMessageContaining("closing");

        assertThatThrownBy(() -> parser.parse("empty-fm", "---\n---\n# Corpo"))
                .isInstanceOf(RunbookParseException.class);
    }

    @Test
    void rejectsMalformedYamlAndUnsafeYamlObjectInstantiation() {
        String malformedYaml = """
                ---
                title: "Unclosed quote
                summary: [broken: yaml
                ---
                # Corpo
                """;

        String unsafeYaml = """
                ---
                title: !!javax.script.ScriptEngineManager []
                summary: "Payload malicioso"
                ---
                # Corpo
                """;

        assertThatThrownBy(() -> parser.parse("malformed-yaml", malformedYaml))
                .isInstanceOf(RunbookParseException.class)
                .hasMessageContaining("YAML");

        assertThatThrownBy(() -> parser.parse("unsafe-yaml", unsafeYaml))
                .isInstanceOf(RunbookParseException.class)
                .hasMessageContaining("YAML");
    }

    @Test
    void rejectsInvalidOptionalListTypes() {
        String stringInsteadOfList = """
                ---
                title: "Tipo inválido"
                summary: "services deve ser lista"
                services: "order-service"
                ---
                # Corpo
                """;

        assertThatThrownBy(() -> parser.parse("bad-services", stringInsteadOfList))
                .isInstanceOf(RunbookParseException.class)
                .hasMessageContaining("services");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "../secret",
            "..\\secret",
            "sub/runbook",
            "sub\\runbook",
            "UpperCase",
            "with_underscore",
            "with space",
            "hikari.md",
            ""
    })
    void rejectsInvalidRunbookIds(String invalidId) {
        assertThat(RunbookParser.isValidRunbookId(invalidId)).isFalse();
        assertThatThrownBy(() -> parser.parse(invalidId, "---\ntitle: A\nsummary: B\n---\nBody"))
                .isInstanceOf(RunbookParseException.class);
    }

    @Test
    void parsesAllFourInitialRepositoryRunbooksWithoutErrors() {
        Path runbooksDir = Path.of("runbooks");
        List<String> expectedIds = List.of(
                "hikari-pool-exhausted",
                "jwt-auth-401",
                "jvm-oom-heap",
                "downstream-timeout-circuit-breaker"
        );

        for (String id : expectedIds) {
            Path file = runbooksDir.resolve(id + ".md");
            RunbookDocument doc = parser.parse(file);

            assertThat(doc.runbookId()).isEqualTo(id);
            assertThat(doc.title()).isNotBlank();
            assertThat(doc.summary()).isNotBlank();
            assertThat(doc.services()).isNotEmpty();
            assertThat(doc.errorCodes()).isNotEmpty();
            assertThat(doc.tags()).isNotEmpty();
            assertThat(doc.content()).contains("# Sintomas");
        }
    }
}
