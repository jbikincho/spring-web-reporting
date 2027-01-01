package io.github.reporting.server.importer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.NewContainer;
import io.github.reporting.server.run.NewResult;
import io.github.reporting.server.run.NewResult.NewAttempt;
import io.github.reporting.server.run.NewResult.NewFailure;
import io.github.reporting.server.run.NewResult.NewSkip;
import io.github.reporting.server.run.TestStatus;

/** TestNG's own testng-results.xml. Names and keys are the same as those of the live listener. */
final class TestNgXmlParser {

    private static final Set<String> METHOD_ATTRIBUTES = Set.of("name", "signature", "description", "status",
            "started-at", "finished-at", "duration-ms", "is-config", "retried", "data-provider", "depends-on-methods",
            "depends-on-groups", "groups", "test-instance-name");

    /** What build tools call the suite and test when there is no testng.xml. */
    private static final Pattern DEFAULT_NAME = Pattern.compile("(?i)(surefire|command line|default|gradle) (suite|test)");

    /** For example "pay(java.lang.String,int)[pri:0, instance:shop.CartTest@222114ba, instance params:[Chrome]]". */
    private static final Pattern SIGNATURE = Pattern.compile("([^.(]++\\([^)]*+\\))(?:\\[pri:.*)?$", Pattern.DOTALL);
    private static final String FACTORY_PARAMETERS = "instance params:[";

    /** The end of a default toString(), such as "User@1b28cdfa". It is different in every run. */
    private static final Pattern IDENTITY = Pattern.compile("@[0-9a-f]{3,8}\\b");

    private final Times times;
    private final Report.Keys keys;

    TestNgXmlParser(Times times, Report.Keys keys) {
        this.times = times;
        this.keys = keys;
    }

    static boolean accepts(XmlElement root) {
        return root.name.equals("testng-results");
    }

    static List<String> classesIn(XmlElement root) {
        return root.children("suite").flatMap(s -> s.children("test")).flatMap(t -> t.children("class"))
                .map(c -> c.attribute("name")).filter(Objects::nonNull).distinct().toList();
    }

    /** A method in the file, which is one attempt of a test. */
    private record Call(XmlElement element, String key, String exactKey) {

        boolean retried() {
            return "true".equals(element.attribute("retried"));
        }

        boolean config() {
            return "true".equals(element.attribute("is-config"));
        }
    }

    Report parse(XmlElement root) {
        var containers = new ArrayList<NewContainer>();
        var tests = new ArrayList<Report.Test>();
        for (var suite : root.children("suite").toList()) {
            var groups = groupsOf(suite);
            var testElements = suite.children("test").toList();
            for (var test : testElements) {
                String container = suite.attribute("name") + " / " + test.attribute("name");
                containers.add(new NewContainer(container, times.instant(test.attribute("started-at")),
                        Times.millis(test.attribute("duration-ms")), null, null, null,
                        Texts.unknown(test.attributes, Set.of("name", "started-at", "finished-at", "duration-ms"))));
                for (var testClass : test.children("class").toList()) {
                    addTests(tests, suite, test, testClass, container, groups, testElements.size() > 1);
                }
            }
        }
        return new Report(Framework.TESTNG, null, containers, tests);
    }

    /** Groups are listed for the whole suite, with the methods that belong to them. */
    private static Map<String, Set<String>> groupsOf(XmlElement suite) {
        var groups = new HashMap<String, Set<String>>();
        suite.children("groups").flatMap(g -> g.children("group"))
                .filter(group -> group.attribute("name") != null).forEach(group -> group.children("method")
                .forEach(m -> groups.computeIfAbsent(m.attribute("class") + "#" + signatureOf(m), k -> new TreeSet<>())
                        .add(group.attribute("name"))));
        return groups;
    }

    private void addTests(List<Report.Test> tests, XmlElement suite, XmlElement test, XmlElement testClass,
            String container, Map<String, Set<String>> groups, boolean severalTests) {
        String className = Objects.requireNonNullElse(testClass.attribute("name"), "Unknown class");
        boolean defaultContainer = isDefaultName(suite) && isDefaultName(test);
        var calls = testClass.children("test-method")
                .sorted(Comparator.comparing(m -> times.instant(m.attribute("started-at")),
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .map(m -> call(m, className, defaultContainer ? "" : "[" + container + "] ")).toList();

        var grouped = groupAttempts(calls);
        for (var attempts : grouped) {
            // Repeated by invocationCount, which the file does not mention. Equal rows of data look different.
            boolean repeated = parametersOf(attempts.getLast().element()).isEmpty()
                    && grouped.stream().filter(a -> a.getLast().key().equals(attempts.getLast().key())).count() > 1;
            tests.add(test(attempts, className, container, defaultContainer, groups, repeated,
                    severalTests ? " - " + test.attribute("name") : ""));
        }
    }

    private static boolean isDefaultName(XmlElement element) {
        String name = element.attribute("name");
        return name == null || DEFAULT_NAME.matcher(name).matches();
    }

    private static Call call(XmlElement method, String className, String prefix) {
        String instance = instanceOf(method);
        boolean config = "true".equals(method.attribute("is-config"));
        String parameters = config ? "" : parametersOf(method).stream().map(String::valueOf)
                .collect(Collectors.joining(", "));
        String exact = prefix + className + "#" + signatureOf(method) + (instance == null ? "" : "(" + instance + ")")
                + (parameters.isEmpty() ? "" : " [" + parameters + "]");
        String key = IDENTITY.matcher(exact).replaceAll("");
        if (key.length() > 1000) {
            key = key.substring(0, 900) + "..." + key.length() + "-" + Integer.toHexString(key.hashCode());
        }
        return new Call(method, key, exact);
    }

    /**
     * Puts the attempts of a test together. The file is not in order of execution and its times have only seconds, so
     * attempts marked "retried" are assigned to the final result with the same parameters.
     */
    private static List<List<Call>> groupAttempts(List<Call> calls) {
        var tests = new ArrayList<List<Call>>();
        var byExactKey = new LinkedHashMap<String, List<Call>>();
        var byKey = new LinkedHashMap<String, List<Call>>();
        for (var call : calls) {
            if (call.config() || !call.retried()) {
                var attempts = new ArrayList<>(List.of(call));
                tests.add(attempts);
                byExactKey.putIfAbsent(call.exactKey(), attempts);
                byKey.putIfAbsent(call.key(), attempts);
            }
        }
        for (var call : calls) {
            if (!call.config() && call.retried()) {
                var attempts = byExactKey.getOrDefault(call.exactKey(), byKey.get(call.key()));
                if (attempts == null) {
                    // The process ended before the last attempt.
                    attempts = new ArrayList<>();
                    attempts.add(call);
                    tests.add(attempts);
                    byKey.put(call.key(), attempts);
                } else {
                    boolean hasFinal = !attempts.getLast().retried();
                    attempts.add(hasFinal ? attempts.size() - 1 : attempts.size(), call);
                }
            }
        }
        return tests;
    }

    private Report.Test test(List<Call> calls, String className, String container, boolean defaultContainer,
            Map<String, Set<String>> groups, boolean repeated, String suffix) {
        var last = calls.getLast();
        var method = last.element();
        int occurrence = keys.occurrence(last.key());
        String name = Objects.requireNonNullElse(method.attribute("name"), "Unknown method");
        String instance = instanceOf(method);
        var parameters = parametersOf(method);
        String shown = parameters.stream().map(p -> IDENTITY.matcher(String.valueOf(p)).replaceAll(""))
                .map(p -> p.length() <= 100 ? p : p.substring(0, 100) + "...").collect(Collectors.joining(", "));

        var extra = new ArrayList<NameValue>();
        if (!defaultContainer) {
            extra.add(new NameValue("Suite and test", container));
        }
        method.children("custom-attributes").flatMap(a -> a.children("custom-attribute")).forEach(a -> {
            var attributeName = a.child("name");
            String value = Objects.requireNonNullElse(Texts.strip(a.childText("value")), "");
            if (attributeName != null && attributeName.attribute("value") != null) {
                extra.add(new NameValue(attributeName.attribute("value"), value.replaceAll("^\\[|]$", "")));
            }
        });
        attributesOf(method).filter(a -> !MentionedFiles.isFileEntry(a.name())).forEach(extra::add);
        extra.addAll(Texts.unknown(method.attributes, METHOD_ATTRIBUTES));

        var tags = new TreeSet<>(groups.getOrDefault(className + "#" + signatureOf(method), Set.of()));
        tags.addAll(list(method.attribute("groups")));
        var description = new NewResult(occurrence == 1 ? last.key() : last.key() + "#" + occurrence, container,
                className, name,
                name + (instance == null ? "" : " (" + instance + ")") + (shown.isEmpty() ? "" : " [" + shown + "]")
                        + (occurrence > 1 || repeated && !last.config() ? " #" + occurrence : "") + suffix,
                signatureOf(method), method.attribute("description"), parameters, List.copyOf(tags),
                list(method.attribute("depends-on-methods")), list(method.attribute("depends-on-groups")),
                method.attribute("data-provider"), last.config(), extra, null);

        var attempts = new ArrayList<Report.Attempt>();
        for (var call : Report.lastAttempts(calls)) {
            attempts.add(attempt(call, attempts.size() + 1));
        }
        return new Report.Test(description, attempts);
    }

    private Report.Attempt attempt(Call call, int number) {
        var method = call.element();
        String source = method.attribute("status");
        // TestNG calls a failed attempt "skipped" when the test is repeated.
        TestStatus status = "FAIL".equals(source) || call.retried() ? TestStatus.FAILED
                : "SKIP".equals(source) ? TestStatus.SKIPPED : TestStatus.PASSED;

        var exception = method.child("exception");
        String type = exception == null ? null : exception.attribute("class");
        String message = exception == null ? null : Texts.strip(exception.childText("message"));
        String stackTrace = exception == null ? null : Stream.of("full-stacktrace", "short-stacktrace")
                .map(exception::childText).filter(Objects::nonNull).findFirst().map(String::strip).orElse(null);
        var failure = exception == null || status == TestStatus.SKIPPED ? null
                : new NewFailure(Texts.kindOf(type), type, message, stackTrace);
        var skip = status == TestStatus.SKIPPED ? new NewSkip(message, stackTrace) : null;

        String output = method.children("reporter-output").flatMap(o -> o.children("line"))
                .map(XmlElement::text).filter(Objects::nonNull).map(String::strip).collect(Collectors.joining("\n"));
        var mentioned = new ArrayList<String>();
        attributesOf(method).filter(a -> MentionedFiles.isFileEntry(a.name())).map(NameValue::value)
                .filter(Objects::nonNull).forEach(mentioned::add);
        mentioned.addAll(MentionedFiles.in(output));

        Instant start = times.instant(method.attribute("started-at"));
        return new Report.Attempt(new NewAttempt(number, status, source, start,
                times.instant(method.attribute("finished-at")), Times.millis(method.attribute("duration-ms")),
                failure, skip, output, null, null), mentioned);
    }

    /** Values that a test set on its result. */
    private static Stream<NameValue> attributesOf(XmlElement method) {
        return method.children("attributes").flatMap(a -> a.children("attribute"))
                .filter(a -> a.attribute("name") != null)
                .map(a -> new NameValue(a.attribute("name"), Texts.strip(a.text())));
    }

    private static String signatureOf(XmlElement method) {
        String signature = Objects.requireNonNullElse(method.attribute("signature"), "");
        Matcher found = SIGNATURE.matcher(signature);
        // "CartTest.pay(java.lang.String,int)[pri:0, ...]" in the list of groups, without the class elsewhere
        int start = signature.indexOf('(');
        if (start < 0 || !found.region(signature.lastIndexOf('.', start) + 1, signature.length()).lookingAt()) {
            return method.attribute("name") + "()";
        }
        return found.group(1).replaceAll(",(?! )", ", ");
    }

    /** Tells objects of the same class apart: the name from ITest, or the parameters of the factory. */
    private static String instanceOf(XmlElement method) {
        if (method.attribute("test-instance-name") != null) {
            return method.attribute("test-instance-name");
        }
        String signature = Objects.requireNonNullElse(method.attribute("signature"), "");
        int start = signature.indexOf(FACTORY_PARAMETERS) + FACTORY_PARAMETERS.length();
        if (start < FACTORY_PARAMETERS.length()) {
            return null;
        }
        int end = signature.indexOf("], attributes: ", start);
        if (end < 0 && signature.endsWith("]]")) {
            end = signature.length() - 2;
        }
        return end < start ? null : IDENTITY.matcher(signature.substring(start, end)).replaceAll("");
    }

    private static List<String> parametersOf(XmlElement method) {
        var parameters = new ArrayList<String>();
        method.children("params").flatMap(p -> p.children("param")).forEach(param -> {
            var value = param.child("value");
            boolean isNull = value == null || "true".equals(value.attribute("is-null"));
            parameters.add(isNull ? null : Objects.requireNonNullElse(Texts.strip(value.text()), ""));
        });
        return parameters;
    }

    private static List<String> list(String text) {
        return text == null ? List.of() : Stream.of(text.split("[,\\s]+")).filter(t -> !t.isBlank()).toList();
    }
}
