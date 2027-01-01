package io.github.reporting.server;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("report")
public record ReportProperties(boolean apiKeyRequired, List<String> apiKeys) {

    public ReportProperties {
        apiKeys = apiKeys == null ? List.of() : apiKeys.stream().filter(key -> !key.isBlank()).toList();
        if (apiKeyRequired && apiKeys.isEmpty()) {
            throw new IllegalArgumentException(
                    "Set REPORT_API_KEYS, or report.api-key-required=false to let anyone send results");
        }
    }
}
