package io.github.reporting.server.web;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.reporting.server.run.Attempt;
import io.github.reporting.server.run.TestResult;
import io.github.reporting.server.run.TestStatus;
import org.bson.types.ObjectId;

/**
 * One test in the report, without its details.
 *
 * @param version changes when the test changes, so the browser can skip rows it already has
 * @param order   start time, used for the order of execution
 * @param group   class or file the test belongs to
 */
public record RowView(
        String id,
        long version,
        long order,
        String group,
        String groupName,
        String groupPackage,
        String status,
        String statusLabel,
        String name,
        String failurePreview,
        String skipReason,
        List<String> badges,
        String duration,
        long durationMs,
        String search,
        boolean expandable) {

    private static final Pattern JAVA_CLASS = Pattern.compile("(?:[\\p{L}_$][\\p{L}\\d_$]*\\.)+[\\p{L}_$][\\p{L}\\d_$]*");

    /** Configuration methods, such as @BeforeMethod, are only interesting when they fail. */
    static boolean isShown(TestResult result) {
        return !result.configMethod() || result.status() == TestStatus.FAILED;
    }

    /** @param javaNames whether names like "com.acme.LoginTest" are a package and a class */
    static RowView of(TestResult r, boolean javaNames) {
        String group = Stream.of(r.className(), r.container()).filter(Objects::nonNull).findFirst().orElse("Other tests");
        int dot = javaNames && group.length() <= 1000 && JAVA_CLASS.matcher(group).matches() ? group.lastIndexOf('.') : -1;

        var last = r.attempts().getLast();
        String message = last.failure() == null || last.failure().message() == null ? null
                : last.failure().message().text();
        String failure = r.status() == TestStatus.FAILED ? Format.firstLine(message, 300) : "";
        String skipReason = r.status() != TestStatus.SKIPPED ? null
                : last.skip() == null || last.skip().reason() == null || last.skip().reason().isBlank()
                        ? "No reason was reported by the test run."
                        : Format.firstLine(last.skip().reason(), 300);

        Instant started = r.startedAt() == null ? new ObjectId(r.id()).getDate().toInstant() : r.startedAt();
        return new RowView(r.id(), r.updatedAt().toEpochMilli(), started.toEpochMilli(), group,
                group.substring(dot + 1), dot < 0 ? "" : group.substring(0, dot),
                r.status().name().toLowerCase(Locale.ROOT), label(r.status()), r.displayName(), failure, skipReason,
                badges(r), Format.duration(r.durationMs()), r.durationMs() == null ? 0 : r.durationMs(),
                Stream.of(group, r.displayName(), failure, skipReason).filter(Objects::nonNull)
                        .collect(Collectors.joining(" ")).toLowerCase(Locale.ROOT),
                isExpandable(r));
    }

    static String label(TestStatus status) {
        return switch (status) {
            case RUNNING -> "Running";
            case PASSED -> "Passed";
            case FAILED -> "Failed";
            case SKIPPED -> "Skipped";
        };
    }

    private static List<String> badges(TestResult r) {
        int screenshots = r.attempts().stream().mapToInt(a -> a.attachments().size()).sum();
        return Stream.of(
                r.configMethod() ? "Configuration method" : null,
                r.flaky() ? "Passed on retry" : null,
                !r.flaky() && r.attempts().size() > 1 ? r.attempts().size() + " attempts" : null,
                screenshots > 0 ? Format.plural(screenshots, "attachment") : null)
                .filter(Objects::nonNull).toList();
    }

    private static boolean isExpandable(TestResult r) {
        return r.status() == TestStatus.FAILED || r.attempts().size() > 1 || !DetailView.facts(r).isEmpty()
                || r.attempts().stream().anyMatch(RowView::hasContent);
    }

    private static boolean hasContent(Attempt a) {
        return a.failure() != null || a.stdout() != null || a.stderr() != null || !a.attachments().isEmpty()
                || !a.missingAttachments().isEmpty() || a.skip() != null && a.skip().details() != null;
    }
}
