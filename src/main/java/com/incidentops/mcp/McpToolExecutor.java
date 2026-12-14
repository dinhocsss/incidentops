package com.incidentops.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.incidentops.domain.IncidentOpsException;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

@Component
public class McpToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(McpToolExecutor.class);

    private final ObjectMapper objectMapper;

    public McpToolExecutor(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    public <T> CallToolResult execute(String toolName, Supplier<T> action) {
        Objects.requireNonNull(toolName, "toolName must not be null");
        Objects.requireNonNull(action, "action must not be null");
        try {
            T payload = action.get();
            String json = objectMapper.writeValueAsString(payload);
            return CallToolResult.builder()
                    .content(List.of(new TextContent(json)))
                    .isError(false)
                    .build();
        } catch (IncidentOpsException ex) {
            String errorText = formatDomainError(ex);
            log.debug("Domain error in MCP tool '{}': {}", toolName, errorText);
            return CallToolResult.builder()
                    .content(List.of(new TextContent(errorText)))
                    .isError(true)
                    .build();
        } catch (Exception ex) {
            log.error("Unexpected error while executing MCP tool '{}'", toolName, ex);
            String errorText = "[INTERNAL_ERROR] An unexpected error occurred while executing '"
                    + toolName + "'. Check server logs for details.";
            return CallToolResult.builder()
                    .content(List.of(new TextContent(errorText)))
                    .isError(true)
                    .build();
        }
    }

    private static String formatDomainError(IncidentOpsException ex) {
        String prefix = "[" + ex.getErrorCode().name() + "]";
        String rawMessage = ex.getMessage() == null ? "" : ex.getMessage().trim();
        if (rawMessage.startsWith(prefix)) {
            return rawMessage;
        }
        return ex.toFormattedMessage();
    }
}
