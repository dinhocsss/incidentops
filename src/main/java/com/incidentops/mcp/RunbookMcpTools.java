package com.incidentops.mcp;

import com.incidentops.mcp.dto.RunbookDetailResponse;
import com.incidentops.mcp.dto.RunbookSearchResponse;
import com.incidentops.service.RunbookService;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
public class RunbookMcpTools {

    private final RunbookService runbookService;
    private final McpToolExecutor toolExecutor;

    public RunbookMcpTools(RunbookService runbookService, McpToolExecutor toolExecutor) {
        this.runbookService = Objects.requireNonNull(runbookService, "runbookService must not be null");
        this.toolExecutor = Objects.requireNonNull(toolExecutor, "toolExecutor must not be null");
    }

    @McpTool(
            name = "search_runbooks",
            description = "Deterministically search local Markdown runbooks by symptoms/query, serviceName boost, "
                    + "and errorCode boost. Returns lightweight metadata summaries and relevance scores "
                    + "(call get_runbook to fetch full Markdown content). All parameters are optional."
    )
    public CallToolResult searchRunbooks(
            @McpToolParam(
                    description = "Optional free-text symptoms, keywords, or error message used for deterministic token scoring.",
                    required = false
            )
            String query,
            @McpToolParam(
                    description = "Optional affected service name used as a score boost (not a hard filter).",
                    required = false
            )
            String serviceName,
            @McpToolParam(
                    description = "Optional error code or exception name used as a score boost (not a hard filter).",
                    required = false
            )
            String errorCode,
            @McpToolParam(
                    description = "Optional maximum number of results to return (default 5, allowed range 1 to 20).",
                    required = false
            )
            Integer limit
    ) {
        return toolExecutor.execute("search_runbooks", () ->
                RunbookSearchResponse.from(runbookService.searchRunbooks(query, serviceName, errorCode, limit))
        );
    }

    @McpTool(
            name = "get_runbook",
            description = "Retrieve complete metadata and full Markdown content for a specific runbook by its runbookId."
    )
    public CallToolResult getRunbook(
            @McpToolParam(
                    description = "Required lowercase runbook slug matching ^[a-z0-9-]+$ (e.g., 'hikari-pool-exhausted').",
                    required = true
            )
            String runbookId
    ) {
        return toolExecutor.execute("get_runbook", () ->
                RunbookDetailResponse.from(runbookService.getRunbook(runbookId))
        );
    }
}
