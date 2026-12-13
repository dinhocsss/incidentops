package com.incidentops.service;

import com.incidentops.config.RunbookProperties;
import com.incidentops.domain.IncidentOpsException;
import com.incidentops.service.RunbookParser.RunbookParseException;
import com.incidentops.service.RunbookSearchResult.RunbookSearchItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

@Service
public class RunbookService {

    private static final Logger log = LoggerFactory.getLogger(RunbookService.class);

    private static final int ERROR_CODE_EXACT_BOOST = 50;
    private static final int ERROR_CODE_CONTAINS_BOOST = 25;
    private static final int SERVICE_EXACT_BOOST = 30;
    private static final int QUERY_METADATA_TOKEN_SCORE = 15;
    private static final int QUERY_TEXT_TOKEN_SCORE = 5;

    private static final Comparator<RunbookSearchItem> SEARCH_COMPARATOR =
            Comparator.comparingInt(RunbookSearchItem::score).reversed()
                    .thenComparing(RunbookSearchItem::runbookId);

    private final RunbookProperties runbookProperties;
    private final RunbookParser runbookParser;

    public RunbookService(RunbookProperties runbookProperties, RunbookParser runbookParser) {
        this.runbookProperties = Objects.requireNonNull(runbookProperties, "runbookProperties must not be null");
        this.runbookParser = Objects.requireNonNull(runbookParser, "runbookParser must not be null");
    }

    public RunbookSearchResult searchRunbooks(
            String query,
            String serviceName,
            String errorCode,
            Integer limit
    ) {
        int resolvedLimit = IncidentService.validateLimit(limit, IncidentService.DEFAULT_SEARCH_LIMIT);
        List<RunbookDocument> documents = loadValidRunbooks();

        String normalizedService = TextNormalizer.normalizeFilter(serviceName);
        String normalizedErrorCode = TextNormalizer.normalizeFilter(errorCode);
        boolean hasQuery = query != null && !query.isBlank();
        List<String> queryTokens = hasQuery ? TextNormalizer.tokenize(query) : List.of();

        boolean hasAnyCriteria = hasQuery || normalizedService != null || normalizedErrorCode != null;

        List<RunbookSearchItem> matched = new ArrayList<>();
        for (RunbookDocument doc : documents) {
            if (!hasAnyCriteria) {
                matched.add(RunbookSearchItem.fromDocument(doc, 0));
            } else {
                int score = scoreRunbook(doc, queryTokens, normalizedService, normalizedErrorCode);
                if (score > 0) {
                    matched.add(RunbookSearchItem.fromDocument(doc, score));
                }
            }
        }

        matched.sort(SEARCH_COMPARATOR);

        int totalMatched = matched.size();
        List<RunbookSearchItem> limited = matched.stream()
                .limit(resolvedLimit)
                .toList();

        return new RunbookSearchResult(totalMatched, limited.size(), limited);
    }

    public RunbookDocument getRunbook(String runbookId) {
        validateRunbookId(runbookId);

        String expectedFileName = runbookId + ".md";
        Path directory = runbookProperties.resolveDirectory().normalize();
        Path filePath = directory.resolve(expectedFileName).normalize();

        if (!filePath.startsWith(directory) || !directory.equals(filePath.getParent())) {
            throw IncidentOpsException.validationError(
                    "Invalid runbookId '" + runbookId + "'. Expected lowercase slug matching ^[a-z0-9-]+$.");
        }

        if (!Files.isRegularFile(filePath)) {
            throw IncidentOpsException.runbookNotFound(runbookId);
        }

        try {
            String realFileName = filePath.toRealPath().getFileName().toString();
            if (!expectedFileName.equals(realFileName)) {
                throw IncidentOpsException.runbookNotFound(runbookId);
            }
        } catch (IOException ex) {
            log.warn("Failed to resolve runbook file '{}': {}", expectedFileName, ex.getMessage());
            throw IncidentOpsException.runbookNotFound(runbookId);
        }

        try {
            return runbookParser.parse(filePath);
        } catch (RunbookParseException ex) {
            log.warn("Ignoring invalid runbook file '{}': {}", filePath.getFileName(), ex.getMessage());
            throw IncidentOpsException.runbookNotFound(runbookId);
        }
    }

    /**
     * Deterministic additive scoring per SPEC Section 6.2:
     * - errorCode exact match in errorCodes: +50 (or case-insensitive containment: +25)
     * - serviceName exact match in services: +30
     * - Per unique query token: +15 in title, +15 in tags, +15 in errorCodes, +5 once in summary/content.
     */
    public static int scoreRunbook(
            RunbookDocument document,
            List<String> queryTokens,
            String normalizedService,
            String normalizedErrorCode
    ) {
        if (document == null) {
            return 0;
        }

        List<String> errorCodesLower = document.errorCodes().stream()
                .map(RunbookService::toLower)
                .toList();
        List<String> servicesLower = document.services().stream()
                .map(RunbookService::toLower)
                .toList();
        List<String> tagsLower = document.tags().stream()
                .map(RunbookService::toLower)
                .toList();
        String titleLower = toLower(document.title());
        String summaryLower = toLower(document.summary());
        String contentLower = toLower(document.content());

        int score = 0;

        if (normalizedErrorCode != null) {
            if (errorCodesLower.stream().anyMatch(normalizedErrorCode::equals)) {
                score += ERROR_CODE_EXACT_BOOST;
            } else if (errorCodesLower.stream().anyMatch(
                    code -> !code.isEmpty()
                            && (code.contains(normalizedErrorCode) || normalizedErrorCode.contains(code)))) {
                score += ERROR_CODE_CONTAINS_BOOST;
            }
        }

        if (normalizedService != null && servicesLower.stream().anyMatch(normalizedService::equals)) {
            score += SERVICE_EXACT_BOOST;
        }

        if (queryTokens != null && !queryTokens.isEmpty()) {
            for (String token : queryTokens) {
                if (titleLower.contains(token)) {
                    score += QUERY_METADATA_TOKEN_SCORE;
                }
                if (tagsLower.stream().anyMatch(tag -> tag.contains(token))) {
                    score += QUERY_METADATA_TOKEN_SCORE;
                }
                if (errorCodesLower.stream().anyMatch(code -> code.contains(token))) {
                    score += QUERY_METADATA_TOKEN_SCORE;
                }
                if (summaryLower.contains(token) || contentLower.contains(token)) {
                    score += QUERY_TEXT_TOKEN_SCORE;
                }
            }
        }

        return score;
    }

    private List<RunbookDocument> loadValidRunbooks() {
        Path directory = runbookProperties.resolveDirectory();
        if (!Files.exists(directory) || !Files.isDirectory(directory)) {
            log.warn("Runbooks directory '{}' does not exist or is not a directory.", directory);
            return List.of();
        }

        List<RunbookDocument> documents = new ArrayList<>();
        try (Stream<Path> entries = Files.list(directory)) {
            List<Path> files = entries
                    .filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();

            for (Path file : files) {
                String fileName = file.getFileName().toString();
                if (!fileName.toLowerCase(Locale.ROOT).endsWith(".md")) {
                    continue;
                }
                try {
                    documents.add(runbookParser.parse(file));
                } catch (RunbookParseException ex) {
                    log.warn("Ignoring invalid runbook file '{}': {}", fileName, ex.getMessage());
                }
            }
        } catch (IOException ex) {
            log.warn("Failed to list runbooks directory '{}': {}", directory, ex.getMessage());
            return List.of();
        }

        return documents;
    }

    private static void validateRunbookId(String runbookId) {
        if (!RunbookParser.isValidRunbookId(runbookId)) {
            throw IncidentOpsException.validationError(
                    "Invalid runbookId '" + runbookId + "'. Expected lowercase slug matching ^[a-z0-9-]+$.");
        }
    }

    private static String toLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
