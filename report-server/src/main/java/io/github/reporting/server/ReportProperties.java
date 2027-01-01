package io.github.reporting.server;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param acceptVideos  whether videos are stored. They and traces need much more space than all other data.
 * @param retentionDays runs that started longer ago are deleted. 0 keeps all runs.
 */
@ConfigurationProperties("report")
public record ReportProperties(boolean apiKeyRequired, List<String> apiKeys, boolean acceptVideos,
        boolean acceptTraces, @DefaultValue("365") int retentionDays) {

    public ReportProperties {
        apiKeys = apiKeys == null ? List.of() : apiKeys.stream().filter(key -> !key.isBlank()).toList();
        if (retentionDays < 0) {
            throw new IllegalArgumentException("REPORT_RETENTION_DAYS must be a number of days, or 0 to keep all runs");
        }
        if (apiKeyRequired && apiKeys.isEmpty()) {
            throw new IllegalArgumentException(
                    "Set REPORT_API_KEYS, or report.api-key-required=false to let anyone send results");
        }
    }
}
