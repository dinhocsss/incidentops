package com.incidentops.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;

/**
 * Flushes HTTP response headers immediately when the MCP Streamable HTTP GET listening stream
 * starts in Servlet async mode without writing an initial SSE event.
 *
 * <p>In Spring AI 1.1.8 / MCP Java SDK 0.18.3, {@code WebMvcStreamableServerTransportProvider}
 * opens {@code GET /mcp} via {@code ServerResponse.sse(..., Duration.ZERO)} and registers the
 * listening stream without emitting bytes. Without an explicit flush, Tomcat buffers the
 * {@code 200 OK} and {@code text/event-stream} headers indefinitely, blocking HTTP clients
 * waiting for response headers.
 */
@Component
public class McpSseHeaderFlushFilter extends OncePerRequestFilter {

    private static final String MCP_ENDPOINT = "/mcp";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        filterChain.doFilter(request, response);

        if (shouldFlushSseHeaders(request, response)) {
            response.flushBuffer();
        }
    }

    private boolean shouldFlushSseHeaders(HttpServletRequest request, HttpServletResponse response) {
        if (!HttpMethod.GET.matches(request.getMethod()) || !MCP_ENDPOINT.equals(request.getRequestURI())) {
            return false;
        }
        if (!request.isAsyncStarted() || response.isCommitted()) {
            return false;
        }
        String contentType = response.getContentType();
        return contentType != null
                && contentType.toLowerCase(Locale.ROOT).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
    }
}
