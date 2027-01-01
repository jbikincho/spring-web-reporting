package io.github.reporting.server.run;

import java.time.Instant;
import java.util.List;

/** One execution of a test. A test has more than one only when it was retried. */
public record Attempt(
        int number,
        TestStatus status,
        String sourceStatus,
        Instant startedAt,
        Instant finishedAt,
        Long durationMs,
        Failure failure,
        Skip skip,
        LogRef stdout,
        LogRef stderr,
        List<Attachment> attachments,
        List<String> missingAttachments) {

    public record Failure(FailureKind kind, String type, LogRef message, LogRef stackTrace) {
    }

    public record Skip(String reason, LogRef details) {
    }
}
