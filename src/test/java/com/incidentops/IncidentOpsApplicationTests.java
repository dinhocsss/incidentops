package com.incidentops;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class IncidentOpsApplicationTests {

    private static final Map<String, String> INITIAL_DATA_SNAPSHOT = snapshotDataDirectory();

    @Autowired
    private Environment environment;

    @Autowired
    private DataSource dataSource;

    @Test
    void contextLoadsWithStreamableSyncMcpAndInMemoryH2() throws Exception {
        assertThat(environment.getProperty("spring.ai.mcp.server.protocol")).isEqualTo("STREAMABLE");
        assertThat(environment.getProperty("spring.ai.mcp.server.type")).isEqualTo("SYNC");
        assertThat(environment.getProperty("spring.jpa.open-in-view", Boolean.class)).isFalse();
        assertThat(environment.getProperty("spring.h2.console.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("spring.datasource.url")).startsWith("jdbc:h2:mem:");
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
}
