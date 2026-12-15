package com.incidentops.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.incidentops.repository.DiagnosticEntryRepository;
import com.incidentops.repository.IncidentRepository;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class McpStreamableHttpIntegrationTest {

    private static final Map<String, String> INITIAL_DATA_SNAPSHOT = snapshotDataDirectory();

    private static final String PROTOCOL_VERSION = "2025-03-26";
    private static final Set<String> EXPECTED_TOOL_NAMES = Set.of(
            "search_runbooks",
            "get_runbook",
            "search_resolved_incidents",
            "create_incident",
            "list_open_incidents",
            "get_incident_details",
            "record_diagnostic_entry",
            "resolve_incident"
    );

    @TempDir
    static Path tempRunbooksDir;

    @DynamicPropertySource
    static void registerRunbookDir(DynamicPropertyRegistry registry) {
        registry.add("incidentops.runbooks.dir", () -> tempRunbooksDir.toAbsolutePath().toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IncidentRepository incidentRepository;

    @Autowired
    private DiagnosticEntryRepository diagnosticEntryRepository;

    @Autowired
    private McpToolExecutor mcpToolExecutor;

    @Autowired
    private DataSource dataSource;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final AtomicLong requestIdSequence = new AtomicLong(1);

    @BeforeAll
    static void createFixtureRunbooks() throws IOException {
        Files.writeString(
                tempRunbooksDir.resolve("hikari-pool-exhausted.md"),
                """
                ---
                title: "HikariCP Connection Pool Exhausted"
                services: ["order-service", "payment-service"]
                errorCodes: ["SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED"]
                tags: ["database", "hikari", "timeout"]
                summary: "Diagnosis and mitigation for HikariCP connection pool exhaustion."
                ---
                # Symptoms
                Requests time out waiting for a JDBC connection from HikariPool.
                """,
                StandardCharsets.UTF_8
        );

        Files.writeString(
                tempRunbooksDir.resolve("jwt-auth-401.md"),
                """
                ---
                title: "JWT Authentication 401 Failures"
                services: ["api-gateway", "auth-service"]
                errorCodes: ["HTTP_401", "JWT_EXPIRED"]
                tags: ["auth", "jwt", "security"]
                summary: "Troubleshooting expired tokens and clock skew causing HTTP 401."
                ---
                # Symptoms
                Clients receive HTTP 401 Unauthorized after key rotation or clock skew.
                """,
                StandardCharsets.UTF_8
        );

        Files.writeString(
                tempRunbooksDir.resolve("broken-runbook.md"),
                "Not valid frontmatter",
                StandardCharsets.UTF_8
        );
    }

    @BeforeEach
    void cleanDatabase() {
        diagnosticEntryRepository.deleteAll();
        incidentRepository.deleteAll();
    }

    @Test
    void initializeAndListToolsReturnsExactlyEightExpectedTools() throws Exception {
        String sessionId = initializeMcpSession();

        JsonNode listResponse = sendJsonRpc(sessionId, "tools/list", Map.of());
        assertThat(listResponse.path("error").isMissingNode() || listResponse.path("error").isNull()).isTrue();

        JsonNode tools = listResponse.path("result").path("tools");
        assertThat(tools.isArray()).isTrue();
        assertThat(tools.size()).isEqualTo(8);

        Map<String, JsonNode> toolsByName = new LinkedHashMap<>();
        for (JsonNode tool : tools) {
            String name = tool.path("name").asText();
            toolsByName.put(name, tool);
            assertThat(tool.path("description").asText()).isNotBlank();
            assertThat(tool.path("inputSchema").path("type").asText()).isEqualTo("object");
        }

        assertThat(toolsByName.keySet()).containsExactlyInAnyOrderElementsOf(EXPECTED_TOOL_NAMES);

        // Verify required vs optional schema declarations on representative tools
        assertRequiredParams(toolsByName.get("get_runbook"), List.of("runbookId"));
        assertRequiredParams(toolsByName.get("create_incident"),
                List.of("title", "description", "serviceName", "severity"));
        assertRequiredParams(toolsByName.get("record_diagnostic_entry"),
                List.of("incidentId", "hypothesis", "actionTaken", "result"));
        assertRequiredParams(toolsByName.get("resolve_incident"),
                List.of("incidentId", "rootCause", "resolutionSummary"));
        assertRequiredParams(toolsByName.get("search_runbooks"), List.of());
        assertRequiredParams(toolsByName.get("list_open_incidents"), List.of());
    }

    @Test
    void fullHappyPathAcrossAllEightMcpTools() throws Exception {
        String sessionId = initializeMcpSession();

        // 1. search_runbooks
        JsonNode searchRunbooksPayload = callToolExpectSuccess(sessionId, "search_runbooks", Map.of(
                "query", "hikari timeout",
                "serviceName", "order-service",
                "errorCode", "SQLTransientConnectionException",
                "limit", 5
        ));
        assertThat(searchRunbooksPayload.path("totalMatched").asInt()).isEqualTo(1);
        assertThat(searchRunbooksPayload.path("returned").asInt()).isEqualTo(1);
        JsonNode firstRunbook = searchRunbooksPayload.path("results").get(0);
        assertThat(firstRunbook.path("runbookId").asText()).isEqualTo("hikari-pool-exhausted");
        assertThat(firstRunbook.path("title").asText()).isEqualTo("HikariCP Connection Pool Exhausted");
        assertThat(firstRunbook.path("summary").asText()).contains("HikariCP");
        assertThat(firstRunbook.path("score").asInt()).isGreaterThan(0);
        assertThat(firstRunbook.has("content")).isFalse();

        // 2. get_runbook
        JsonNode runbookDetail = callToolExpectSuccess(sessionId, "get_runbook", Map.of(
                "runbookId", "hikari-pool-exhausted"
        ));
        assertThat(runbookDetail.path("runbookId").asText()).isEqualTo("hikari-pool-exhausted");
        assertThat(runbookDetail.path("title").asText()).isEqualTo("HikariCP Connection Pool Exhausted");
        assertThat(runbookDetail.path("content").asText()).contains("# Symptoms");
        assertThat(jsonStringList(runbookDetail.path("services"))).contains("order-service", "payment-service");
        assertThat(jsonStringList(runbookDetail.path("errorCodes"))).contains("SQLTransientConnectionException");
        assertThat(jsonStringList(runbookDetail.path("tags"))).contains("database", "hikari", "timeout");

        // 3. create_incident
        JsonNode createdIncident = callToolExpectSuccess(sessionId, "create_incident", Map.of(
                "title", "Checkout DB timeouts under traffic spike",
                "description", "Intermittent JDBC connection timeouts on order checkout.",
                "serviceName", "order-service",
                "severity", "critical",
                "errorCode", "SQLTransientConnectionException",
                "tags", List.of("Database", "hikari", " database ")
        ));
        long incidentId = createdIncident.path("id").asLong();
        assertThat(incidentId).isPositive();
        assertThat(createdIncident.path("serviceName").asText()).isEqualTo("order-service");
        assertThat(createdIncident.path("severity").asText()).isEqualTo("CRITICAL");
        assertThat(createdIncident.path("status").asText()).isEqualTo("OPEN");
        assertThat(createdIncident.path("errorCode").asText()).isEqualTo("SQLTransientConnectionException");
        assertThat(jsonStringList(createdIncident.path("tags"))).containsExactly("database", "hikari");
        assertThat(createdIncident.path("diagnosticCount").asLong()).isZero();
        assertThat(createdIncident.path("createdAt").asText()).isNotBlank();
        assertThat(createdIncident.path("updatedAt").asText()).isNotBlank();

        // 4. list_open_incidents
        JsonNode openIncidents = callToolExpectSuccess(sessionId, "list_open_incidents", Map.of(
                "serviceName", "ORDER-SERVICE",
                "severity", "CRITICAL",
                "limit", 10
        ));
        assertThat(openIncidents.path("totalOpen").asLong()).isEqualTo(1L);
        assertThat(openIncidents.path("returned").asInt()).isEqualTo(1);
        assertThat(openIncidents.path("incidents").get(0).path("id").asLong()).isEqualTo(incidentId);

        // 5. record_diagnostic_entry (first check -> OPEN to INVESTIGATING)
        JsonNode firstDiag = callToolExpectSuccess(sessionId, "record_diagnostic_entry", Map.of(
                "incidentId", incidentId,
                "hypothesis", "CPU saturation causing DB pool starvation",
                "actionTaken", "Check CPU utilization on order-service pods",
                "result", "RULED_OUT",
                "evidence", "Average CPU stayed at 21% over the last 15 minutes"
        ));
        assertThat(firstDiag.path("incidentId").asLong()).isEqualTo(incidentId);
        assertThat(firstDiag.path("incidentStatus").asText()).isEqualTo("INVESTIGATING");
        assertThat(firstDiag.path("statusTransitioned").asBoolean()).isTrue();
        assertThat(firstDiag.path("entry").path("id").asLong()).isPositive();
        assertThat(firstDiag.path("entry").path("result").asText()).isEqualTo("RULED_OUT");

        // Second check (CONFIRMED -> stays INVESTIGATING, statusTransitioned = false)
        JsonNode secondDiag = callToolExpectSuccess(sessionId, "record_diagnostic_entry", Map.of(
                "incidentId", incidentId,
                "hypothesis", "Slow unindexed query holding HikariCP connections",
                "actionTaken", "Inspect pg_stat_activity for long-running checkout queries",
                "result", "CONFIRMED",
                "evidence", "SELECT on orders table running for 28s without composite index"
        ));
        assertThat(secondDiag.path("incidentStatus").asText()).isEqualTo("INVESTIGATING");
        assertThat(secondDiag.path("statusTransitioned").asBoolean()).isFalse();
        assertThat(secondDiag.path("entry").path("result").asText()).isEqualTo("CONFIRMED");

        // 6. get_incident_details
        JsonNode details = callToolExpectSuccess(sessionId, "get_incident_details", Map.of(
                "incidentId", incidentId
        ));
        assertThat(details.path("id").asLong()).isEqualTo(incidentId);
        assertThat(details.path("status").asText()).isEqualTo("INVESTIGATING");
        assertThat(details.path("rootCause").isNull()).isTrue();
        assertThat(details.path("resolutionSummary").isNull()).isTrue();
        assertThat(details.path("resolvedAt").isNull()).isTrue();
        assertThat(jsonStringList(details.path("ruledOutActions")))
                .containsExactly("Check CPU utilization on order-service pods");
        assertThat(details.path("diagnostics").size()).isEqualTo(2);
        assertThat(details.path("diagnostics").get(0).path("result").asText()).isEqualTo("RULED_OUT");
        assertThat(details.path("diagnostics").get(1).path("result").asText()).isEqualTo("CONFIRMED");

        // 7. resolve_incident
        JsonNode resolved = callToolExpectSuccess(sessionId, "resolve_incident", Map.of(
                "incidentId", incidentId,
                "rootCause", "Missing composite index on orders(customer_id, created_at) caused pool exhaustion",
                "resolutionSummary", "Created composite index concurrently and restored normal checkout latency"
        ));
        assertThat(resolved.path("id").asLong()).isEqualTo(incidentId);
        assertThat(resolved.path("status").asText()).isEqualTo("RESOLVED");
        assertThat(resolved.path("rootCause").asText()).contains("composite index");
        assertThat(resolved.path("resolutionSummary").asText()).contains("restored normal checkout latency");
        assertThat(resolved.path("resolvedAt").asText()).isNotBlank();
        assertThat(resolved.path("diagnostics").size()).isEqualTo(2);

        // 8. search_resolved_incidents
        JsonNode resolvedSearch = callToolExpectSuccess(sessionId, "search_resolved_incidents", Map.of(
                "query", "composite index checkout",
                "serviceName", "order-service",
                "errorCode", "SQLTransientConnectionException",
                "tag", "hikari",
                "limit", 5
        ));
        assertThat(resolvedSearch.path("totalMatched").asInt()).isEqualTo(1);
        assertThat(resolvedSearch.path("returned").asInt()).isEqualTo(1);
        JsonNode matchedIncident = resolvedSearch.path("results").get(0);
        assertThat(matchedIncident.path("id").asLong()).isEqualTo(incidentId);
        assertThat(matchedIncident.path("serviceName").asText()).isEqualTo("order-service");
        assertThat(matchedIncident.path("severity").asText()).isEqualTo("CRITICAL");
        assertThat(matchedIncident.path("score").asInt()).isGreaterThan(0);
        assertThat(matchedIncident.path("resolvedAt").asText()).isNotBlank();
    }

    @Test
    void allFiveDomainErrorsReturnCleanIsErrorWithoutStackTrace() throws Exception {
        String sessionId = initializeMcpSession();

        // 1. [VALIDATION_ERROR] — path traversal in runbookId & invalid limit
        String pathTraversalErr = callToolExpectError(sessionId, "get_runbook", Map.of(
                "runbookId", "../application.yml"
        ), "VALIDATION_ERROR");
        assertThat(pathTraversalErr).contains("runbookId");

        String invalidLimitErr = callToolExpectError(sessionId, "list_open_incidents", Map.of(
                "limit", 99
        ), "VALIDATION_ERROR");
        assertThat(invalidLimitErr).contains("limit");

        // 2. [RUNBOOK_NOT_FOUND]
        String runbookNotFoundErr = callToolExpectError(sessionId, "get_runbook", Map.of(
                "runbookId", "non-existent-runbook"
        ), "RUNBOOK_NOT_FOUND");
        assertThat(runbookNotFoundErr).contains("non-existent-runbook");

        // 3. [INCIDENT_NOT_FOUND]
        String incidentNotFoundErr = callToolExpectError(sessionId, "get_incident_details", Map.of(
                "incidentId", 999999L
        ), "INCIDENT_NOT_FOUND");
        assertThat(incidentNotFoundErr).contains("999999");

        // 4. [DUPLICATE_DIAGNOSTIC]
        JsonNode incident = callToolExpectSuccess(sessionId, "create_incident", Map.of(
                "title", "Duplicate diagnostic test incident",
                "description", "Verifying deterministic duplicate diagnostic detection.",
                "serviceName", "payment-service",
                "severity", "HIGH"
        ));
        long incidentId = incident.path("id").asLong();

        JsonNode firstDiag = callToolExpectSuccess(sessionId, "record_diagnostic_entry", Map.of(
                "incidentId", incidentId,
                "hypothesis", "Check pool metrics",
                "actionTaken", "Verify HikariCP active connections!",
                "result", "RULED_OUT"
        ));
        long firstEntryId = firstDiag.path("entry").path("id").asLong();

        String duplicateErr = callToolExpectError(sessionId, "record_diagnostic_entry", Map.of(
                "incidentId", incidentId,
                "hypothesis", "Recheck pool metrics",
                "actionTaken", "  verify   hikaricp active connections? ",
                "result", "INCONCLUSIVE",
                "allowRepeat", false
        ), "DUPLICATE_DIAGNOSTIC");
        assertThat(duplicateErr)
                .contains("id=" + firstEntryId)
                .contains("Verify HikariCP active connections!")
                .contains("RULED_OUT")
                .contains("allowRepeat=true");

        // 5. [INCIDENT_ALREADY_RESOLVED]
        callToolExpectSuccess(sessionId, "resolve_incident", Map.of(
                "incidentId", incidentId,
                "rootCause", "Transient upstream timeout",
                "resolutionSummary", "Upstream recovered and retry backoff adjusted"
        ));

        callToolExpectError(sessionId, "record_diagnostic_entry", Map.of(
                "incidentId", incidentId,
                "hypothesis", "Post-resolution check",
                "actionTaken", "Inspect logs after resolution",
                "result", "INCONCLUSIVE"
        ), "INCIDENT_ALREADY_RESOLVED");

        callToolExpectError(sessionId, "resolve_incident", Map.of(
                "incidentId", incidentId,
                "rootCause", "Second resolve attempt",
                "resolutionSummary", "Should be rejected"
        ), "INCIDENT_ALREADY_RESOLVED");
    }

    @Test
    void unexpectedExceptionsReturnCleanInternalErrorWithoutLeakingDetails() {
        CallToolResult result = mcpToolExecutor.execute("test_tool", () -> {
            throw new IllegalStateException("Sensitive internal SQL detail");
        });

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).hasSize(1);
        assertThat(result.content().get(0)).isInstanceOf(TextContent.class);

        String text = ((TextContent) result.content().get(0)).text();
        assertThat(text).startsWith("[INTERNAL_ERROR] ");
        assertThat(text)
                .doesNotContain("IllegalStateException")
                .doesNotContain("Sensitive internal SQL detail")
                .doesNotContain("\tat ")
                .doesNotContain("com.incidentops.");
    }

    @Test
    void getMcpListeningStreamFlushesSseHeadersImmediatelyAndClosesCleanly() throws Exception {
        String sessionId = initializeMcpSession();

        HttpRequest sseRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(2))
                .header("Accept", "text/event-stream")
                .header("Mcp-Session-Id", sessionId)
                .GET()
                .build();

        long startedNanos = System.nanoTime();
        HttpResponse<InputStream> sseResponse = httpClient.send(
                sseRequest,
                HttpResponse.BodyHandlers.ofInputStream()
        );
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();

        try (InputStream stream = sseResponse.body()) {
            assertThat(sseResponse.statusCode()).isEqualTo(200);
            assertThat(sseResponse.headers().firstValue("content-type").orElse(""))
                    .startsWith("text/event-stream");
            assertThat(elapsedMillis).isLessThan(2000L);
            assertThat(stream).isNotNull();
        }

        HttpRequest deleteRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(5))
                .header("Mcp-Session-Id", sessionId)
                .DELETE()
                .build();

        HttpResponse<String> deleteResponse = httpClient.send(
                deleteRequest,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
        assertThat(deleteResponse.statusCode()).isBetween(200, 299);
    }

    @Test
    void h2ConsoleIsNotAccessibleAndDataDirectoryIsNotCreated() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/h2-console"))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(404);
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

    private String initializeMcpSession() throws Exception {
        Map<String, Object> initParams = Map.of(
                "protocolVersion", PROTOCOL_VERSION,
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "incidentops-e2e-test", "version", "1.0.0")
        );

        Map<String, Object> initBody = new LinkedHashMap<>();
        initBody.put("jsonrpc", "2.0");
        initBody.put("id", requestIdSequence.getAndIncrement());
        initBody.put("method", "initialize");
        initBody.put("params", initParams);

        HttpResponse<String> initHttpResponse = postMcp(null, initBody);
        assertThat(initHttpResponse.statusCode()).isEqualTo(200);

        String sessionId = initHttpResponse.headers().firstValue("mcp-session-id").orElse(null);
        assertThat(sessionId).isNotBlank();

        JsonNode initJson = parseJsonRpcBody(initHttpResponse);
        assertThat(initJson.path("result").path("serverInfo").path("name").asText()).isEqualTo("incidentops");
        assertThat(initJson.path("result").path("capabilities").has("tools")).isTrue();

        // Send notifications/initialized
        Map<String, Object> notificationBody = new LinkedHashMap<>();
        notificationBody.put("jsonrpc", "2.0");
        notificationBody.put("method", "notifications/initialized");

        HttpResponse<String> notifResponse = postMcp(sessionId, notificationBody);
        assertThat(notifResponse.statusCode()).isBetween(200, 299);

        return sessionId;
    }

    private JsonNode callToolExpectSuccess(String sessionId, String toolName, Map<String, Object> arguments)
            throws Exception {
        JsonNode response = sendJsonRpc(sessionId, "tools/call", Map.of(
                "name", toolName,
                "arguments", arguments
        ));
        assertThat(response.path("error").isMissingNode() || response.path("error").isNull())
                .as("Unexpected JSON-RPC error for tool %s: %s", toolName, response)
                .isTrue();

        JsonNode result = response.path("result");
        assertThat(result.path("isError").asBoolean(false))
                .as("Expected success for tool %s but got error: %s", toolName, result)
                .isFalse();

        JsonNode content = result.path("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content.size()).isEqualTo(1);
        assertThat(content.get(0).path("type").asText()).isEqualTo("text");

        String jsonText = content.get(0).path("text").asText();
        return objectMapper.readTree(jsonText);
    }

    private String callToolExpectError(
            String sessionId,
            String toolName,
            Map<String, Object> arguments,
            String expectedErrorCode
    ) throws Exception {
        JsonNode response = sendJsonRpc(sessionId, "tools/call", Map.of(
                "name", toolName,
                "arguments", arguments
        ));
        assertThat(response.path("error").isMissingNode() || response.path("error").isNull())
                .as("Expected tool-level isError instead of JSON-RPC error for %s: %s", toolName, response)
                .isTrue();

        JsonNode result = response.path("result");
        assertThat(result.path("isError").asBoolean(false))
                .as("Expected isError=true for tool %s: %s", toolName, result)
                .isTrue();

        JsonNode content = result.path("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content.size()).isEqualTo(1);
        assertThat(content.get(0).path("type").asText()).isEqualTo("text");

        String errorText = content.get(0).path("text").asText();
        String expectedPrefix = "[" + expectedErrorCode + "] ";
        assertThat(errorText).startsWith(expectedPrefix);
        assertThat(errorText.substring(expectedPrefix.length()))
                .as("Error code prefix must not be duplicated in: %s", errorText)
                .doesNotContain("[" + expectedErrorCode + "]");
        assertThat(errorText)
                .doesNotContain("\tat ")
                .doesNotContain("com.incidentops.")
                .doesNotContain("java.lang.")
                .doesNotContain("Exception:");

        return errorText;
    }

    private JsonNode sendJsonRpc(String sessionId, String method, Map<String, Object> params) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", requestIdSequence.getAndIncrement());
        body.put("method", method);
        body.put("params", params);

        HttpResponse<String> response = postMcp(sessionId, body);
        assertThat(response.statusCode())
                .as("HTTP status for %s with body %s", method, response.body())
                .isEqualTo(200);
        return parseJsonRpcBody(response);
    }

    private HttpResponse<String> postMcp(String sessionId, Map<String, Object> payload) throws Exception {
        String jsonBody = objectMapper.writeValueAsString(payload);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));

        if (sessionId != null) {
            builder.header("Mcp-Session-Id", sessionId);
        }

        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode parseJsonRpcBody(HttpResponse<String> response) throws IOException {
        String contentType = response.headers().firstValue("content-type").orElse("");
        String rawBody = response.body();
        if (contentType.contains("text/event-stream")) {
            StringBuilder dataBuilder = new StringBuilder();
            for (String line : rawBody.split("\\R")) {
                if (line.startsWith("data:")) {
                    String data = line.substring("data:".length()).trim();
                    if (!data.isEmpty()) {
                        dataBuilder.append(data);
                    }
                }
            }
            String sseJson = dataBuilder.toString();
            assertThat(sseJson)
                    .as("Expected JSON payload inside SSE stream, raw body was: %s", rawBody)
                    .isNotBlank();
            return objectMapper.readTree(sseJson);
        }
        return objectMapper.readTree(rawBody);
    }

    private static void assertRequiredParams(JsonNode toolNode, List<String> expectedRequired) {
        JsonNode requiredNode = toolNode.path("inputSchema").path("required");
        List<String> actual = requiredNode.isArray() ? jsonStringList(requiredNode) : List.of();
        assertThat(actual)
                .as("Required parameters for tool %s", toolNode.path("name").asText())
                .containsExactlyInAnyOrderElementsOf(expectedRequired);
    }

    private static List<String> jsonStringList(JsonNode arrayNode) {
        List<String> values = new ArrayList<>();
        if (arrayNode != null && arrayNode.isArray()) {
            for (JsonNode item : arrayNode) {
                values.add(item.asText());
            }
        }
        return values;
    }
}
