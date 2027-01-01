package io.github.reporting.server.importer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.github.reporting.server.run.FailureKind;
import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.NewContainer;
import io.github.reporting.server.run.NewResult;
import io.github.reporting.server.run.NewResult.NewAttempt;
import io.github.reporting.server.run.NewResult.NewFailure;
import io.github.reporting.server.run.NewResult.NewSkip;
import io.github.reporting.server.run.TestStatus;
import tools.jackson.databind.JsonNode;

/** The output of Playwright's JSON reporter. The rules are those of the live reporter, see convert.ts there. */
final class PlaywrightJsonParser {

    private static final int MAX_STEPS = 200;
    private static final Pattern EXPECT = Pattern.compile("\\bexpect(?:\\.\\w{1,50}+){0,5}+\\(");
    private static final Pattern ERROR_TYPE = Pattern.compile("^(\\w+(?:Error|Exception))\\b");

    private final Times times;
    private final Report.Keys keys;
    private final List<Report.Test> tests = new ArrayList<>();
    private boolean severalProjects;

    PlaywrightJsonParser(Times times, Report.Keys keys) {
        this.times = times;
        this.keys = keys;
    }

    static boolean accepts(JsonNode root) {
        return root.path("suites").isArray() && root.path("config").isObject();
    }

    Report parse(JsonNode root) {
        var config = root.path("config");
        severalProjects = config.path("projects").size() > 1;
        for (var file : root.path("suites")) {
            addSuite(file, List.of());
        }
        int number = 0;
        for (var error : root.path("errors")) {
            tests.add(globalError(error, ++number));
        }

        var properties = new ArrayList<NameValue>();
        if (text(config, "version") != null) {
            properties.add(new NameValue("Playwright version", text(config, "version")));
        }
        config.path("metadata").properties().forEach(m -> properties.add(new NameValue(m.getKey(),
                m.getValue().isString() ? m.getValue().stringValue() : m.getValue().toString())));
        var stats = root.path("stats");
        var container = new NewContainer("Playwright", times.instant(text(stats, "startTime")),
                duration(stats.path("duration")), properties, null, null, null);
        return new Report(Framework.PLAYWRIGHT, null, List.of(container), tests);
    }

    /** The first level is the file. Below it are the groups made with test.describe(). */
    private void addSuite(JsonNode suite, List<String> titles) {
        for (var spec : suite.path("specs")) {
            for (var test : spec.path("tests")) {
                tests.add(test(spec, test, titles));
            }
        }
        for (var group : suite.path("suites")) {
            var inner = new ArrayList<>(titles);
            if (text(group, "title") != null) {
                inner.add(text(group, "title"));
            }
            addSuite(group, inner);
        }
    }

    private Report.Test test(JsonNode spec, JsonNode test, List<String> titles) {
        String file = Objects.requireNonNullElse(text(spec, "file"), "Unknown file");
        String title = Objects.requireNonNullElse(text(spec, "title"), "Test without a name");
        String project = text(test, "projectName");
        var path = new ArrayList<>(titles);
        path.add(title);
        String name = String.join(" › ", path);
        String key = (project == null ? "" : "[" + project + "] ") + file + " › " + name;
        int occurrence = keys.occurrence(key);
        String suffix = occurrence == 1 ? "" : " #" + occurrence;

        var results = new ArrayList<JsonNode>();
        test.path("results").forEach(results::add);
        var extra = new ArrayList<NameValue>();
        for (var annotation : test.path("annotations")) {
            String description = text(annotation, "description");
            extra.add(new NameValue(text(annotation, "type"), description == null ? "yes" : description));
        }
        extra.add(new NameValue("Location", file + ":" + spec.path("line").asInt(0)));
        if ("failed".equals(text(test, "expectedStatus"))) {
            extra.add(new NameValue("Expected status", "failed"));
        }
        if (!results.isEmpty()) {
            if (results.getLast().path("workerIndex").asInt(-1) >= 0) {
                extra.add(new NameValue("Worker", results.getLast().path("workerIndex").asString()));
            }
            String steps = steps(results.getLast().path("steps"));
            if (!steps.isEmpty()) {
                extra.add(new NameValue("Steps", steps));
            }
        }

        var tags = new ArrayList<String>();
        for (var tag : spec.path("tags")) {
            if (tag.isString()) {
                // The JSON report leaves the "@" out.
                tags.add(tag.stringValue().startsWith("@") ? tag.stringValue() : "@" + tag.stringValue());
            }
        }
        var description = new NewResult(key + suffix, project == null ? file : project + " / " + file, file, title,
                name + suffix + (severalProjects && project != null ? " - " + project : ""), null, null, null, tags,
                null, null, null, false, extra, null);

        var attempts = new ArrayList<Report.Attempt>();
        for (var result : Report.lastAttempts(results)) {
            attempts.add(attempt(test, result, attempts.size() + 1));
        }
        if (attempts.isEmpty()) {
            attempts.add(new Report.Attempt(new NewAttempt(1, TestStatus.SKIPPED, null, null, null, null, null,
                    new NewSkip("The run ended before this test started", null), null, null, null), List.of()));
        }
        return new Report.Test(description, attempts);
    }

    private Report.Attempt attempt(JsonNode test, JsonNode result, int number) {
        String source = text(result, "status");
        TestStatus status = source == null || source.equals("skipped") || source.equals("interrupted")
                ? TestStatus.SKIPPED
                : source.equals(text(test, "expectedStatus")) ? TestStatus.PASSED : TestStatus.FAILED;

        NewFailure failure = null;
        if (status != TestStatus.SKIPPED && !result.path("errors").isEmpty()) {
            failure = failure(result);
        } else if (status == TestStatus.FAILED) {
            failure = new NewFailure(FailureKind.ASSERTION, null, "passed".equals(source)
                    ? "The test passed, but it is marked with test.fail()"
                    : "The test ended as \"" + source + "\"", null);
        }

        var mentioned = new ArrayList<String>();
        var included = new ArrayList<UploadedFile>();
        for (var attachment : result.path("attachments")) {
            if (text(attachment, "path") != null) {
                mentioned.add(text(attachment, "path"));
            } else if (text(attachment, "body") != null) {
                included.add(new UploadedFile(text(attachment, "name"), text(attachment, "contentType"),
                        decode(text(attachment, "body"))));
            }
        }
        Instant start = times.instant(text(result, "startTime"));
        Long duration = duration(result.path("duration"));
        return new Report.Attempt(new NewAttempt(number, status, source, start, Times.end(start, duration), duration,
                failure, status == TestStatus.SKIPPED ? new NewSkip(skipReason(test, source), null) : null,
                output(result.path("stdout")), output(result.path("stderr")), null), mentioned, included);
    }

    private static String skipReason(JsonNode test, String status) {
        if ("interrupted".equals(status)) {
            return "The test was interrupted, because the run was stopped";
        }
        for (var annotation : test.path("annotations")) {
            String type = text(annotation, "type");
            if ("skip".equals(type) || "fixme".equals(type)) {
                String description = text(annotation, "description");
                return description != null ? description : type.equals("fixme") ? "Marked with test.fixme()" : null;
            }
        }
        return "Did not run, because a test or hook before it failed";
    }

    /** "error" has the first error in full. "errors" has all of them, as they are printed in the terminal. */
    private static NewFailure failure(JsonNode result) {
        var first = result.path("error");
        var messages = new ArrayList<String>();
        for (var error : result.path("errors")) {
            messages.add(colourless(error, "message"));
        }
        String firstMessage = first.isObject() ? colourless(first, "message") : messages.getFirst();
        var stackTrace = new ArrayList<String>();
        stackTrace.add(first.isObject() ? trace(first) : messages.getFirst());
        stackTrace.addAll(messages.subList(1, messages.size()));
        return failure(firstMessage, messages.size(), String.join("\n\n", stackTrace),
                messages.stream().anyMatch(m -> EXPECT.matcher(m).find()));
    }

    private static NewFailure failure(String message, int count, String stackTrace, boolean assertion) {
        Matcher type = ERROR_TYPE.matcher(message);
        return new NewFailure(assertion ? FailureKind.ASSERTION : FailureKind.ERROR, type.find() ? type.group(1) : null,
                count > 1 ? count + " errors. The first one:\n" + message : message, stackTrace);
    }

    private static String trace(JsonNode error) {
        String stack = colourless(error, "stack");
        String snippet = colourless(error, "snippet");
        return (stack.isEmpty() ? colourless(error, "message") : stack) + (snippet.isEmpty() ? "" : "\n\n" + snippet);
    }

    /** An error outside of all tests, such as a failed global setup. */
    private static Report.Test globalError(JsonNode error, int number) {
        String message = colourless(error, "message");
        var description = new NewResult("Errors outside of tests #" + number, null, "Errors outside of tests", null,
                message.isEmpty() ? "Unknown error" : Texts.firstLine(message), null, null, null, null, null, null,
                null, true, null, null);
        return new Report.Test(description, List.of(new Report.Attempt(new NewAttempt(1, TestStatus.FAILED, null, null,
                null, null, failure(message, 1, trace(error), EXPECT.matcher(message).find()), null, null, null, null),
                List.of())));
    }

    private static String steps(JsonNode steps) {
        var lines = new ArrayList<String>();
        addSteps(steps, "", lines);
        String shown = lines.stream().limit(MAX_STEPS).collect(Collectors.joining("\n"));
        return lines.size() <= MAX_STEPS ? shown : shown + "\n... and " + (lines.size() - MAX_STEPS) + " more";
    }

    private static void addSteps(JsonNode steps, String indent, List<String> lines) {
        for (var step : steps) {
            lines.add(indent + Texts.firstLine(colourless(step, "title")) + " (" + duration(step.path("duration"))
                    + " ms)" + (step.path("error").isObject() ? " - failed" : ""));
            addSteps(step.path("steps"), indent + "  ", lines);
        }
    }

    /** Each part is {"text": ...}, or {"buffer": ...} in Base64 if it is not text. */
    private static String output(JsonNode parts) {
        var all = new StringBuilder();
        for (var part : parts) {
            if (text(part, "buffer") != null) {
                all.append(new String(decode(text(part, "buffer")), StandardCharsets.UTF_8));
            } else if (part.path("text").isString()) {
                all.append(part.path("text").stringValue());
            }
        }
        return all.isEmpty() ? null : Texts.withoutColours(all.toString());
    }

    private static byte[] decode(String base64) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            return base64.getBytes(StandardCharsets.UTF_8);
        }
    }

    private static String colourless(JsonNode node, String field) {
        String text = text(node, field);
        return text == null ? "" : Texts.withoutColours(text);
    }

    private static Long duration(JsonNode node) {
        return node.isNumber() ? Math.max(0, Math.round(node.doubleValue())) : null;
    }

    /** Null if the field is missing, empty or not a text. */
    private static String text(JsonNode node, String field) {
        var value = node.path(field);
        return value.isString() ? Texts.blankToNull(value.stringValue()) : null;
    }
}
