package com.incidentops.service;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class RunbookParser {

    public static final Pattern RUNBOOK_ID_PATTERN = Pattern.compile("^[a-z0-9-]+$");
    private static final String FRONTMATTER_DELIMITER = "---";

    public static boolean isValidRunbookId(String runbookId) {
        return runbookId != null && RUNBOOK_ID_PATTERN.matcher(runbookId).matches();
    }

    public RunbookDocument parse(Path filePath) {
        if (filePath == null) {
            throw new RunbookParseException("File path must not be null");
        }
        String fileName = filePath.getFileName().toString();
        if (!fileName.endsWith(".md")) {
            throw new RunbookParseException("File does not have .md extension");
        }
        String runbookId = fileName.substring(0, fileName.length() - 3);
        if (!isValidRunbookId(runbookId)) {
            throw new RunbookParseException("Runbook ID '" + runbookId + "' does not match ^[a-z0-9-]+$");
        }

        String rawContent;
        try {
            rawContent = Files.readString(filePath, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new RunbookParseException("Failed to read file: " + ex.getMessage(), ex);
        }

        return parse(runbookId, rawContent);
    }

    public RunbookDocument parse(String runbookId, String rawContent) {
        if (!isValidRunbookId(runbookId)) {
            throw new RunbookParseException("Runbook ID '" + runbookId + "' does not match ^[a-z0-9-]+$");
        }
        if (rawContent == null || rawContent.isEmpty()) {
            throw new RunbookParseException("Runbook content is empty");
        }

        String normalized = normalizeLineEndings(rawContent);
        FrontmatterParts parts = extractFrontmatter(normalized);
        Map<?, ?> metadata = parseYamlMetadata(parts.frontmatterYaml());

        String title = extractRequiredString(metadata, "title");
        String summary = extractRequiredString(metadata, "summary");
        List<String> services = extractOptionalStringList(metadata, "services");
        List<String> errorCodes = extractOptionalStringList(metadata, "errorCodes");
        List<String> tags = extractOptionalStringList(metadata, "tags");

        return new RunbookDocument(
                runbookId,
                title,
                summary,
                services,
                errorCodes,
                tags,
                parts.body()
        );
    }

    private static String normalizeLineEndings(String rawContent) {
        String content = rawContent;
        if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
            content = content.substring(1);
        }
        return content.replace("\r\n", "\n").replace("\r", "\n");
    }

    private static FrontmatterParts extractFrontmatter(String normalizedContent) {
        int firstNewline = normalizedContent.indexOf('\n');
        if (firstNewline == -1) {
            throw new RunbookParseException("Missing YAML frontmatter delimited by ---");
        }
        String openingLine = normalizedContent.substring(0, firstNewline);
        if (!FRONTMATTER_DELIMITER.equals(openingLine)) {
            throw new RunbookParseException("File must start with YAML frontmatter delimiter ---");
        }

        int searchFrom = firstNewline + 1;
        int closingLineStart = -1;
        int closingLineEnd = -1;
        int length = normalizedContent.length();

        while (searchFrom <= length) {
            int nextNewline = normalizedContent.indexOf('\n', searchFrom);
            int lineEnd = nextNewline == -1 ? length : nextNewline;
            String line = normalizedContent.substring(searchFrom, lineEnd);
            if (FRONTMATTER_DELIMITER.equals(line)) {
                closingLineStart = searchFrom;
                closingLineEnd = lineEnd;
                break;
            }
            if (nextNewline == -1) {
                break;
            }
            searchFrom = nextNewline + 1;
        }

        if (closingLineStart == -1) {
            throw new RunbookParseException("Missing closing YAML frontmatter delimiter ---");
        }

        String frontmatterYaml = normalizedContent.substring(firstNewline + 1, closingLineStart);
        if (frontmatterYaml.isBlank()) {
            throw new RunbookParseException("YAML frontmatter is empty");
        }

        String rawBody = closingLineEnd < length
                ? normalizedContent.substring(closingLineEnd + 1)
                : "";
        String body = stripLeadingBlankLines(rawBody).stripTrailing();

        return new FrontmatterParts(frontmatterYaml, body);
    }

    private static String stripLeadingBlankLines(String text) {
        int start = 0;
        while (start < text.length() && text.charAt(start) == '\n') {
            start++;
        }
        return text.substring(start);
    }

    private static Map<?, ?> parseYamlMetadata(String frontmatterYaml) {
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Object loaded;
        try {
            loaded = yaml.load(frontmatterYaml);
        } catch (YAMLException | IllegalArgumentException ex) {
            throw new RunbookParseException("Malformed or unsafe YAML frontmatter: " + ex.getMessage(), ex);
        }

        if (!(loaded instanceof Map<?, ?> map)) {
            throw new RunbookParseException("YAML frontmatter must be a key-value mapping");
        }
        return map;
    }

    private static String extractRequiredString(Map<?, ?> metadata, String fieldName) {
        Object value = metadata.get(fieldName);
        if (!(value instanceof String str) || str.isBlank()) {
            throw new RunbookParseException("Missing or blank required frontmatter field '" + fieldName + "'");
        }
        return str.trim();
    }

    private static List<String> extractOptionalStringList(Map<?, ?> metadata, String fieldName) {
        Object value = metadata.get(fieldName);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> rawList)) {
            throw new RunbookParseException("Frontmatter field '" + fieldName + "' must be a list of strings");
        }

        Set<String> items = new LinkedHashSet<>();
        for (Object element : rawList) {
            if (element == null) {
                continue;
            }
            if (!(element instanceof String str)) {
                throw new RunbookParseException(
                        "Frontmatter field '" + fieldName + "' must contain only string entries");
            }
            String trimmed = str.trim();
            if (!trimmed.isEmpty()) {
                items.add(trimmed);
            }
        }
        return List.copyOf(items);
    }

    private record FrontmatterParts(String frontmatterYaml, String body) {
    }

    public static class RunbookParseException extends RuntimeException {

        public RunbookParseException(String message) {
            super(message);
        }

        public RunbookParseException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
