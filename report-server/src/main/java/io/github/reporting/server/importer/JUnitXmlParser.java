package io.github.reporting.server.importer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import io.github.reporting.server.run.FailureKind;
import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.NewContainer;
import io.github.reporting.server.run.NewResult;
import io.github.reporting.server.run.NewResult.NewAttempt;
import io.github.reporting.server.run.NewResult.NewFailure;
import io.github.reporting.server.run.NewResult.NewSkip;
import io.github.reporting.server.run.TestStatus;

/** JUnit XML as written by Maven Surefire and Failsafe, Gradle, and many other tools. */
final class JUnitXmlParser {

    private static final Set<String> SUITE_ATTRIBUTES = Set.of("name", "time", "timestamp", "hostname", "tests",
            "errors", "skipped", "failures", "flakes", "version");
    private static final Set<String> TEST_ATTRIBUTES = Set.of("name", "classname", "time", "timestamp", "group");

    /** What the build tools call a failed @BeforeAll or @AfterAll. Older ones use the name of the class, or none. */
    private static final Set<String> CLASS_FAILURES = Set.of("initializationError", "executionError", "");

    private final Times times;
    private final Report.Keys keys;

    JUnitXmlParser(Times times, Report.Keys keys) {
        this.times = times;
        this.keys = keys;
    }

    static boolean accepts(XmlElement root) {
        return root.name.equals("testsuite") || root.name.equals("testsuites");
    }

    /** The names of all classes in the file. */
    static List<String> classesIn(XmlElement root) {
        return suites(root).flatMap(s -> s.children("testcase").map(t -> classOf(t, s))).distinct().toList();
    }

    Report parse(XmlElement root) {
        var containers = new ArrayList<NewContainer>();
        var tests = new ArrayList<Report.Test>();
        String hostname = null;
        for (var suite : suites(root).toList()) {
            // A suite that only groups others has nothing to show.
            if (suite.child("testsuite") == null || suite.child("testcase") != null) {
                containers.add(new NewContainer(suite.attribute("name"), times.instant(suite.attribute("timestamp")),
                        Times.seconds(suite.attribute("time")), propertiesOf(suite),
                        suite.childText("system-out"), suite.childText("system-err"),
                        Texts.unknown(suite.attributes, SUITE_ATTRIBUTES)));
            }
            hostname = hostname == null ? suite.attribute("hostname") : hostname;
            suite.children("testcase").map(test -> test(test, suite)).forEach(tests::add);
        }
        return new Report(Framework.JUNIT, hostname, containers, tests);
    }

    private static Stream<XmlElement> suites(XmlElement element) {
        var nested = element.children("testsuite").flatMap(JUnitXmlParser::suites);
        return element.name.equals("testsuite") ? Stream.concat(Stream.of(element), nested) : nested;
    }

    private static String classOf(XmlElement test, XmlElement suite) {
        return Stream.of(test.attribute("classname"), suite.attribute("name")).filter(Objects::nonNull).findFirst()
                .orElse("Unknown class");
    }

    private Report.Test test(XmlElement test, XmlElement suite) {
        String className = classOf(test, suite);
        String name = Objects.requireNonNullElse(test.attributes.get("name"), "");
        boolean failed = test.child("failure") != null || test.child("error") != null;
        boolean classFailure = failed && (CLASS_FAILURES.contains(name) || name.equals(className));

        var mentioned = new ArrayList<String>();
        var extra = new ArrayList<NameValue>();
        for (var property : propertiesOf(test)) {
            if (MentionedFiles.isFileEntry(property.name()) && property.value() != null) {
                mentioned.add(property.value());
            } else {
                extra.add(property);
            }
        }
        extra.addAll(Texts.unknown(test.attributes, TEST_ATTRIBUTES));

        String group = test.attribute("group");
        String key = className + "#" + name;
        int occurrence = keys.occurrence(key);
        String displayName = classFailure ? className.substring(className.lastIndexOf('.') + 1) + " (setup or cleanup)"
                : name.isBlank() ? "Test without a name" : name;
        var description = new NewResult(occurrence == 1 ? key : key + "#" + occurrence,
                suite.attribute("name"), className, classFailure ? null : Texts.blankToNull(methodOf(name)),
                occurrence == 1 ? displayName : displayName + " #" + occurrence,
                null, null, null, group == null ? null : Arrays.stream(group.split(",")).map(String::strip).toList(),
                null, null, null, classFailure, extra, null);
        return new Report.Test(description, attempts(test, mentioned));
    }

    /** "pays(String)[2]" becomes "pays". */
    static String methodOf(String name) {
        return name.replaceFirst("[(\\[{].*", "").strip();
    }

    private List<Report.Attempt> attempts(XmlElement test, List<String> mentioned) {
        // A test that passed in the end has its failures in flaky..., one that failed every time in rerun...
        var earlier = test.children.stream()
                .filter(c -> c.name.equals("flakyFailure") || c.name.equals("flakyError")).toList();
        var later = test.children.stream()
                .filter(c -> c.name.equals("rerunFailure") || c.name.equals("rerunError")).toList();
        var all = new ArrayList<XmlElement>(earlier);
        all.add(test);
        all.addAll(later);
        all = new ArrayList<>(Report.lastAttempts(all));

        var attempts = new ArrayList<Report.Attempt>();
        for (var element : all) {
            attempts.add(element == test ? mainAttempt(test, attempts.size() + 1, mentioned)
                    : repeated(element, attempts.size() + 1));
        }
        return attempts;
    }

    private Report.Attempt mainAttempt(XmlElement test, int number, List<String> mentioned) {
        var failed = Stream.of(test.child("failure"), test.child("error")).filter(Objects::nonNull).findFirst();
        var skipped = test.child("skipped");
        TestStatus status = failed.isPresent() ? TestStatus.FAILED
                : skipped != null ? TestStatus.SKIPPED : TestStatus.PASSED;
        String source = failed.map(f -> f.name).orElse(skipped != null ? "skipped" : "passed");
        Instant start = times.instant(test.attribute("timestamp"));
        Long duration = Times.seconds(test.attribute("time"));
        return attempt(test, new NewAttempt(number, status, source, start, Times.end(start, duration), duration,
                failed.map(JUnitXmlParser::failure).orElse(null), status == TestStatus.SKIPPED ? skip(skipped) : null,
                test.childText("system-out"), test.childText("system-err"), null), mentioned);
    }

    /** The report has no times for the attempts that did not decide the result. */
    private Report.Attempt repeated(XmlElement element, int number) {
        return attempt(element, new NewAttempt(number, TestStatus.FAILED, element.name, null, null,
                Times.seconds(element.attribute("time")), failure(element), null,
                element.childText("system-out"), element.childText("system-err"), null), List.of());
    }

    private static Report.Attempt attempt(XmlElement element, NewAttempt attempt, List<String> mentioned) {
        var files = new ArrayList<>(mentioned);
        files.addAll(MentionedFiles.in(attempt.stdout()));
        files.addAll(MentionedFiles.in(attempt.stderr()));
        return new Report.Attempt(attempt, files);
    }

    private static NewFailure failure(XmlElement element) {
        String type = element.attribute("type");
        String original = element.attribute("message");
        String message = Texts.withoutType(original, type);
        // Gradle puts the type into the message, and calls every exception a "failure".
        boolean onlyTypeIsReliable = !Objects.equals(message, original);
        FailureKind kind = element.name.endsWith("rror") ? FailureKind.ERROR
                : onlyTypeIsReliable ? Texts.kindOf(type) : FailureKind.ASSERTION;
        String stackTrace = Stream.of(element.text(), element.childText("stackTrace")).filter(Objects::nonNull)
                .findFirst().map(String::strip).orElse(null);
        return new NewFailure(kind, type, message, stackTrace);
    }

    private static NewSkip skip(XmlElement skipped) {
        String type = skipped.attribute("type");
        String details = Texts.strip(skipped.text());
        String reason = Texts.withoutType(skipped.attribute("message"), type);
        return new NewSkip(reason == null ? Texts.withoutType(Texts.firstLine(details), type) : reason, details);
    }

    private static List<NameValue> propertiesOf(XmlElement element) {
        return element.children("properties").flatMap(p -> p.children("property"))
                .filter(p -> p.attribute("name") != null)
                .map(p -> new NameValue(p.attribute("name"),
                        p.attributes.containsKey("value") ? p.attributes.get("value") : Texts.strip(p.text())))
                .toList();
    }
}
