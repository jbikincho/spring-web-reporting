package io.github.reporting.client;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One attempt of one test, with the full description of the test. Fields that are not set are not sent. */
public final class TestAttempt {

    public enum Status { RUNNING, PASSED, FAILED, SKIPPED }

    private final String testKey;
    private final int number;
    private final Status status;
    private final Map<String, Object> test = new LinkedHashMap<>();
    private final Map<String, Object> attempt = new LinkedHashMap<>();
    private final List<Map<String, Object>> extra = new ArrayList<>();
    private final List<Attachment> attachments = new ArrayList<>();
    private final List<String> missingAttachments = new ArrayList<>();

    /**
     * @param testKey identifies the test in the run, including its parameters
     * @param number  1 for the first attempt, 2 for the first retry
     */
    public TestAttempt(String testKey, int number, Status status) {
        this.testKey = testKey;
        this.number = number;
        this.status = status;
        attempt.put("number", number);
        attempt.put("status", status.name());
    }

    public TestAttempt className(String name) {
        return test("className", name);
    }

    public TestAttempt methodName(String name) {
        return test("methodName", name);
    }

    public TestAttempt displayName(String name) {
        return test("displayName", name);
    }

    public TestAttempt signature(String signature) {
        return test("signature", signature);
    }

    public TestAttempt container(String name) {
        return test("container", name);
    }

    public TestAttempt tags(Collection<String> tags) {
        return test("tags", new ArrayList<>(tags));
    }

    public TestAttempt description(String text) {
        return test("description", text);
    }

    /** @param values in order. A null entry is a null parameter. */
    public TestAttempt parameters(List<String> values) {
        return test("parameters", new ArrayList<>(values));
    }

    public TestAttempt dependsOn(Collection<String> methods, Collection<String> groups) {
        test("dependsOnMethods", new ArrayList<>(methods));
        return test("dependsOnGroups", new ArrayList<>(groups));
    }

    public TestAttempt dataProvider(String name) {
        return test("dataProvider", name);
    }

    /** For methods that prepare or clean up, such as {@code @BeforeAll}. They are not counted as tests. */
    public TestAttempt configMethod() {
        return test("configMethod", true);
    }

    public TestAttempt extra(String name, String value) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", name);
        entry.put("value", value);
        extra.add(entry);
        return this;
    }

    public TestAttempt sourceStatus(String status) {
        return attempt("sourceStatus", status);
    }

    public TestAttempt started(Instant time) {
        return attempt("startedAt", time);
    }

    public TestAttempt finished(Instant time) {
        return attempt("finishedAt", time);
    }

    public TestAttempt failure(Throwable error) {
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("kind", error instanceof AssertionError ? "ASSERTION" : "ERROR");
        failure.put("type", error.getClass().getName());
        failure.put("message", messageOf(error));
        failure.put("stackTrace", stackTraceOf(error));
        return attempt("failure", failure);
    }

    public TestAttempt skip(String reason, Throwable cause) {
        Map<String, Object> skip = new LinkedHashMap<>();
        skip.put("reason", reason);
        skip.put("details", cause == null ? null : stackTraceOf(cause));
        return attempt("skip", skip);
    }

    public TestAttempt stdout(String text) {
        return attempt("stdout", text);
    }

    public TestAttempt stderr(String text) {
        return attempt("stderr", text);
    }

    public TestAttempt attachments(Collection<Attachment> files) {
        attachments.addAll(files);
        return this;
    }

    public TestAttempt missingAttachment(String name) {
        missingAttachments.add(name);
        return this;
    }

    Status status() {
        return status;
    }

    /** Identifies the attempt, for example to drop "running" when the result is already known. */
    String id() {
        return testKey + "#" + number;
    }

    List<Attachment> attachments() {
        return attachments;
    }

    boolean hasOutput() {
        return attempt.containsKey("stdout") || attempt.containsKey("stderr");
    }

    String toJson() {
        return toJson(attachments, true);
    }

    /** Names everything that is left out, because the report should say what is missing. */
    String toJson(Collection<Attachment> sentFiles, boolean withOutput) {
        Map<String, Object> sent = new LinkedHashMap<>(attempt);
        List<String> missing = new ArrayList<>(missingAttachments);
        for (Attachment file : attachments) {
            if (!sentFiles.contains(file)) {
                missing.add(file.name() + " (too large)");
            }
        }
        if (!withOutput) {
            if (sent.remove("stdout") != null) {
                missing.add("standard output (too large)");
            }
            if (sent.remove("stderr") != null) {
                missing.add("standard error (too large)");
            }
        }
        return json(sent, missing);
    }

    private String json(Map<String, Object> attemptFields, List<String> missing) {
        Map<String, Object> allAttemptFields = new LinkedHashMap<>(attemptFields);
        allAttemptFields.put("missingAttachments", missing);
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("testKey", testKey);
        all.putAll(test);
        all.put("extra", extra);
        all.put("attempt", allAttemptFields);
        return Json.write(all);
    }

    private TestAttempt test(String name, Object value) {
        if (value != null) {
            test.put(name, value);
        }
        return this;
    }

    private TestAttempt attempt(String name, Object value) {
        if (value != null) {
            attempt.put(name, value);
        }
        return this;
    }

    /** Exceptions are written by test authors, so even these methods can fail. */
    private static String messageOf(Throwable error) {
        try {
            return error.getMessage();
        } catch (RuntimeException e) {
            return "The message could not be read: " + e;
        }
    }

    private static String stackTraceOf(Throwable error) {
        try {
            StringWriter text = new StringWriter();
            error.printStackTrace(new PrintWriter(text, true));
            return text.toString();
        } catch (RuntimeException e) {
            return error.getClass().getName() + " (the stack trace could not be read: " + e + ")";
        }
    }
}
