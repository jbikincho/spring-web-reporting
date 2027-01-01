package io.github.reporting.server;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** @param acceptVideos whether videos are stored. They and traces need much more space than all other data. */
@ConfigurationProperties("report")
public record ReportProperties(boolean apiKeyRequired, List<String> apiKeys, boolean acceptVideos,
        boolean acceptTraces) {

    public ReportProperties {
        apiKeys = apiKeys == null ? List.of() : apiKeys.stream().filter(key -> !key.isBlank()).toList();
        if (apiKeyRequired && apiKeys.isEmpty()) {
            throw new IllegalArgumentException(
                    "Set REPORT_API_KEYS, or report.api-key-required=false to let anyone send results");
        }
    }
}
