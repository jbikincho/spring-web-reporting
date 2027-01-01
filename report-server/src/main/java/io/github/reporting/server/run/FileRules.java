package io.github.reporting.server.run;

import java.util.regex.Pattern;

import io.github.reporting.server.ReportProperties;
import org.springframework.stereotype.Component;

/** Decides which files of a test are stored. */
@Component
class FileRules {

    private static final Pattern TRACE = Pattern.compile("(?i)trace.*\\.zip");

    private final ReportProperties properties;

    FileRules(ReportProperties properties) {
        this.properties = properties;
    }

    /** Returns why the file is not stored, or null if it is. */
    String refusal(String name, String contentType) {
        if (!properties.acceptVideos() && contentType.startsWith("video/")) {
            return "videos are not stored";
        }
        if (!properties.acceptTraces() && TRACE.matcher(name).matches()) {
            return "traces are not stored";
        }
        return null;
    }
}
