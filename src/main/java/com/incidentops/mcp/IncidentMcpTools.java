package com.incidentops.mcp;

import com.incidentops.mcp.dto.IncidentDetailResponse;
import com.incidentops.mcp.dto.IncidentSummaryResponse;
import com.incidentops.mcp.dto.OpenIncidentsResponse;
import com.incidentops.mcp.dto.RecordDiagnosticResponse;
import com.incidentops.mcp.dto.ResolvedIncidentSearchResponse;
import com.incidentops.service.IncidentService;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

@Component
public class IncidentMcpTools {

    private final IncidentService incidentService;
    private final McpToolExecutor toolExecutor;

    public IncidentMcpTools(IncidentService incidentService, McpToolExecutor toolExecutor) {
        this.incidentService = Objects.requireNonNull(incidentService, "incidentService must not be null");
        this.toolExecutor = Objects.requireNonNull(toolExecutor, "toolExecutor must not be null");
    }

    @McpTool(
            name = "search_resolved_incidents",
            description = "Deterministically search previously RESOLVED incidents by optional free-text query "
                    + "and optional exact filters (serviceName, errorCode, tag). All parameters are optional."
    )
    public CallToolResult searchResolvedIncidents(
            @McpToolParam(
                    description = "Optional free-text symptoms or keywords for deterministic token scoring.",
                    required = false
            )
            String query,
            @McpToolParam(
                    description = "Optional exact service name filter (case-insensitive).",
                    required = false
            )
            String serviceName,
            @McpToolParam(
                    description = "Optional exact error code filter (case-insensitive).",
                    required = false
            )
            String errorCode,
            @McpToolParam(
                    description = "Optional exact tag filter (case-insensitive).",
                    required = false
            )
            String tag,
            @McpToolParam(
                    description = "Optional maximum number of results to return (default 5, allowed range 1 to 20).",
                    required = false
            )
            Integer limit
    ) {
        return toolExecutor.execute("search_resolved_incidents", () ->
                ResolvedIncidentSearchResponse.from(
                        incidentService.searchResolvedIncidents(query, serviceName, errorCode, tag, limit)
                )
        );
    }

    @McpTool(
            name = "create_incident",
            description = "Create and persist a new software incident in OPEN status."
    )
    public CallToolResult createIncident(
            @McpToolParam(
                    description = "Required concise incident title (non-blank, max 200 characters).",
                    required = true
            )
            String title,
            @McpToolParam(
                    description = "Required detailed description of symptoms and impact (non-blank, max 4000 characters).",
                    required = true
            )
            String description,
            @McpToolParam(
                    description = "Required affected service name (non-blank, max 120 characters).",
                    required = true
            )
            String serviceName,
            @McpToolParam(
                    description = "Required incident severity: CRITICAL, HIGH, MEDIUM, or LOW (case-insensitive).",
                    required = true
            )
            String severity,
            @McpToolParam(
                    description = "Optional error code or exception identifier (max 150 characters).",
                    required = false
            )
            String errorCode,
            @McpToolParam(
                    description = "Optional list of tags (normalized to lowercase, trimmed, deduplicated).",
                    required = false
            )
            List<String> tags
    ) {
        return toolExecutor.execute("create_incident", () ->
                IncidentSummaryResponse.from(
                        incidentService.createIncident(title, description, serviceName, severity, errorCode, tags)
                )
        );
    }

    @McpTool(
            name = "list_open_incidents",
            description = "List active incidents (status OPEN or INVESTIGATING) ordered by severity descending "
                    + "(CRITICAL > HIGH > MEDIUM > LOW) and createdAt descending. All parameters are optional."
    )
    public CallToolResult listOpenIncidents(
            @McpToolParam(
                    description = "Optional service name filter (case-insensitive).",
                    required = false
            )
            String serviceName,
            @McpToolParam(
                    description = "Optional severity filter: CRITICAL, HIGH, MEDIUM, or LOW (case-insensitive).",
                    required = false
            )
            String severity,
            @McpToolParam(
                    description = "Optional maximum number of incidents to return (default 10, allowed range 1 to 20).",
                    required = false
            )
            Integer limit
    ) {
        return toolExecutor.execute("list_open_incidents", () ->
                OpenIncidentsResponse.from(incidentService.listOpenIncidents(serviceName, severity, limit))
        );
    }

    @McpTool(
            name = "get_incident_details",
            description = "Retrieve full incident details, chronological diagnostic history, "
                    + "and a summary list of already ruled-out actions."
    )
    public CallToolResult getIncidentDetails(
            @McpToolParam(
                    description = "Required positive numeric ID of the incident.",
                    required = true
            )
            Long incidentId
    ) {
        return toolExecutor.execute("get_incident_details", () ->
                IncidentDetailResponse.from(incidentService.getIncidentDetails(incidentId))
        );
    }

    @McpTool(
            name = "record_diagnostic_entry",
            description = "Record a diagnostic check on an active incident. Automatically transitions OPEN -> INVESTIGATING "
                    + "on the first entry and blocks equivalent repeated actions unless allowRepeat is true."
    )
    public CallToolResult recordDiagnosticEntry(
            @McpToolParam(
                    description = "Required positive numeric ID of the incident.",
                    required = true
            )
            Long incidentId,
            @McpToolParam(
                    description = "Required hypothesis being tested (non-blank, max 1000 characters).",
                    required = true
            )
            String hypothesis,
            @McpToolParam(
                    description = "Required diagnostic action, query, or check executed (non-blank, max 1000 characters).",
                    required = true
            )
            String actionTaken,
            @McpToolParam(
                    description = "Required diagnostic outcome: CONFIRMED, RULED_OUT, or INCONCLUSIVE (case-insensitive).",
                    required = true
            )
            String result,
            @McpToolParam(
                    description = "Optional evidence, log excerpt, or summary observation (max 4000 characters).",
                    required = false
            )
            String evidence,
            @McpToolParam(
                    description = "Optional flag to intentionally allow repeating an equivalent action (default false).",
                    required = false
            )
            Boolean allowRepeat
    ) {
        return toolExecutor.execute("record_diagnostic_entry", () ->
                RecordDiagnosticResponse.from(
                        incidentService.recordDiagnosticEntry(
                                incidentId, hypothesis, actionTaken, result, evidence, allowRepeat
                        )
                )
        );
    }

    @McpTool(
            name = "resolve_incident",
            description = "Resolve an active incident (OPEN or INVESTIGATING) by recording rootCause and resolutionSummary. "
                    + "Transitions status terminally to RESOLVED."
    )
    public CallToolResult resolveIncident(
            @McpToolParam(
                    description = "Required positive numeric ID of the incident.",
                    required = true
            )
            Long incidentId,
            @McpToolParam(
                    description = "Required confirmed root cause of the incident (non-blank, max 2000 characters).",
                    required = true
            )
            String rootCause,
            @McpToolParam(
                    description = "Required summary of the resolution applied (non-blank, max 4000 characters).",
                    required = true
            )
            String resolutionSummary
    ) {
        return toolExecutor.execute("resolve_incident", () ->
                IncidentDetailResponse.from(
                        incidentService.resolveIncident(incidentId, rootCause, resolutionSummary)
                )
        );
    }
}
