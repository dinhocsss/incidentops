package com.incidentops;

import com.incidentops.config.RunbookProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(RunbookProperties.class)
public class IncidentOpsApplication {

    public static void main(String[] args) {
        SpringApplication.run(IncidentOpsApplication.class, args);
    }
}
