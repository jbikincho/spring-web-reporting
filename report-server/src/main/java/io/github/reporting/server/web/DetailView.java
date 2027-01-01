package io.github.reporting.server.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.reporting.server.run.Attachment;
import io.github.reporting.server.run.Attempt;
import io.github.reporting.server.run.FailureKind;
import io.github.reporting.server.run.LogRef;
import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.TestResult;
import io.github.reporting.server.run.TestStatus;

/** The opened part of a test: what happened in each attempt, newest first, and the remaining fields. */
public record DetailView(List<AttemptView> attempts, List<NameValue> facts) {

    private static final Set<String> IMAGES = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");

    public record AttemptView(
            String heading,
            FailureView failure,
            LogView skipDetails,
            List<FileView> screenshots,
            List<FileView> files,
            List<String> missing,
            boolean noScreenshot,
            LogView stdout,
            LogView stderr) {
    }

    public record FailureView(String kind, String type, LogView message, LogView stackTrace, List<StackLine> lines) {
    }

    /** @param fileId set when {@code text} is only the beginning */
    public record LogView(String text, long lineCount, String size, String fileId) {

        static LogView of(LogRef log) {
            return log == null ? null
                    : new LogView(log.text(), log.text().lines().count(), Format.size(log.sizeBytes()), log.fileId());
        }

        public String lines() {
            return fileId == null ? Format.plural(lineCount, "line") : size;
        }
    }

    public record FileView(String name, String fileId, String size, String caption) {
    }

    static DetailView of(TestResult r) {
        int count = r.attempts().size();
        var attempts = r.attempts().reversed().stream().map(a -> attempt(r, a, count)).toList();
        return new DetailView(attempts, facts(r));
    }

    private static AttemptView attempt(TestResult r, Attempt a, int count) {
        var screenshots = new ArrayList<FileView>();
        var files = new ArrayList<FileView>();
        for (Attachment file : a.attachments()) {
            var view = new FileView(file.name(), file.fileId(), Format.size(file.size()),
                    r.displayName() + ": " + file.name());
            (IMAGES.contains(file.contentType()) ? screenshots : files).add(view);
        }
        String heading = count == 1 ? null
                : "Attempt " + a.number() + ": " + RowView.label(a.status()).toLowerCase(Locale.ROOT);
        return new AttemptView(heading, failure(a), a.skip() == null ? null : LogView.of(a.skip().details()),
                screenshots, files, a.missingAttachments(),
                a.status() == TestStatus.FAILED && screenshots.isEmpty(),
                LogView.of(a.stdout()), LogView.of(a.stderr()));
    }

    private static FailureView failure(Attempt a) {
        if (a.failure() == null) {
            return a.status() == TestStatus.FAILED
                    ? new FailureView("Failed without an error message", null, null, null, List.of()) : null;
        }
        var stackTrace = LogView.of(a.failure().stackTrace());
        return new FailureView(
                a.failure().kind() == FailureKind.ERROR ? "Error: the test threw an unexpected exception"
                        : "Assertion failed",
                a.failure().type(), LogView.of(a.failure().message()), stackTrace,
                stackTrace == null ? List.of() : StackLine.parse(stackTrace.text()));
    }

    /** Fields that only some frameworks provide. */
    static List<NameValue> facts(TestResult r) {
        var facts = new ArrayList<NameValue>();
        add(facts, "Description", r.description());
        add(facts, "Signature", r.signature());
        add(facts, "Parameters", r.parameters().stream().map(String::valueOf).collect(Collectors.joining(", ")));
        add(facts, "Tags", String.join(", ", r.tags()));
        add(facts, "Data provider", r.dataProvider());
        add(facts, "Depends on methods", String.join(", ", r.dependsOnMethods()));
        add(facts, "Depends on groups", String.join(", ", r.dependsOnGroups()));
        facts.addAll(r.extra());
        return facts;
    }

    private static void add(List<NameValue> facts, String name, String value) {
        if (value != null && !value.isBlank()) {
            facts.add(new NameValue(name, value));
        }
    }
}
