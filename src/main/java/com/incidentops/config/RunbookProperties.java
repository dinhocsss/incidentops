package com.incidentops.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "incidentops.runbooks")
public record RunbookProperties(@DefaultValue(RunbookProperties.DEFAULT_DIR) String dir) {

    public static final String DEFAULT_DIR = "./runbooks";

    public RunbookProperties {
        if (dir == null || dir.isBlank()) {
            dir = DEFAULT_DIR;
        }
    }

    public Path resolveDirectory() {
        return Path.of(dir);
    }
}
