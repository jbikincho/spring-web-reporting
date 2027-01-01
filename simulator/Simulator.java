import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Plays the results in simulator/data as if the tests were running now. Needs only a JDK:
 *
 *   REPORT_API_KEY=... java simulator/Simulator.java --suite checkout-ui
 *
 * Options:
 *   --url http://localhost:8080   report server
 *   --suite demo                  suite name
 *   --pause 1000                  milliseconds per test, 0 sends everything as fast as possible
 *   --copies 1                    repeats the 20 tests, for example 250 gives 5,000 tests
 *   --no-finish                   stops without the finish call, like a crashed test process
 */
public class Simulator {

    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final Path DATA = Path.of("simulator/data").toAbsolutePath();
    static final String KEY = System.getenv().getOrDefault("REPORT_API_KEY", "");

    /** Everything is read from XML before the threads start, because Java's XML objects are not thread-safe. */
    record Test(String className, String name, String method, List<Map<String, Object>> attempts, List<Path> screenshots) {
    }

    public static void main(String[] args) throws Exception {
        String server = option(args, "--url", "http://localhost:8080");
        String suite = option(args, "--suite", "demo");
        long pause = Long.parseLong(option(args, "--pause", "1000"));
        int copies = Integer.parseInt(option(args, "--copies", "1"));
        boolean finish = !List.of(args).contains("--no-finish");

        var tests = new ArrayList<Test>();
        for (int copy = 1; copy <= copies; copy++) {
            tests.addAll(load(copies == 1 ? "" : "$" + copy));
        }

        String runs = server + "/api/v1/suites/" + suite + "/runs";
        String started = post(runs, json(map("framework", "JUNIT", "title", "Checkout UI tests", "hostname", "ci-runner-07",
                "expectedTests", tests.size(), "meta", List.of(map("name", "Branch", "value", "main"),
                        map("name", "Browser", "value", "Chrome 129")))));
        String index = find(started, "\"runIndex\":(\\d+)");
        String run = runs + "/" + index;
        System.out.println("Report: " + server + "/suites/" + suite + "/runs/" + index);

        try (var executor = Executors.newFixedThreadPool(pause == 0 ? 16 : 1)) {
            var jobs = tests.stream().<Callable<Void>>map(test -> () -> {
                play(run, test, pause);
                return null;
            }).toList();
            for (var job : executor.invokeAll(jobs)) {
                job.get();
            }
        }
        if (finish) {
            post(run + "/finish", "{}");
        }
        System.out.println(finish ? "Finished" : "Stopped without finishing");
    }

    static void play(String run, Test test, long pause) throws Exception {
        String start = Instant.now().toString();
        if (pause > 0) {
            send(run, test, map("number", 1, "status", "RUNNING", "startedAt", start), List.of());
            Thread.sleep(pause);
        }
        for (var attempt : test.attempts) {
            var started = new LinkedHashMap<>(attempt);
            started.put("startedAt", start);
            send(run, test, started, attempt == test.attempts.getFirst() ? test.screenshots : List.of());
        }
    }

    static List<Map<String, Object>> attempts(Element xml) {
        var attempts = new ArrayList<Map<String, Object>>();
        for (String tag : List.of("flakyFailure", "flakyError")) {
            for (Element flaky : children(xml, tag)) {
                attempts.add(map("number", attempts.size() + 1, "status", "FAILED",
                        "failure", failure(flaky, tag.equals("flakyError"), text(flaky, "stackTrace")),
                        "stdout", text(flaky, "system-out")));
            }
        }
        var failures = children(xml, "failure");
        var errors = children(xml, "error");
        var skipped = children(xml, "skipped");
        String status = !failures.isEmpty() || !errors.isEmpty() ? "FAILED" : !skipped.isEmpty() ? "SKIPPED" : "PASSED";
        var last = map("number", attempts.size() + 1, "status", status,
                "durationMs", Math.round(Double.parseDouble(xml.getAttribute("time")) * 1000),
                "stdout", text(xml, "system-out"), "stderr", text(xml, "system-err"));
        if (status.equals("FAILED")) {
            Element failure = failures.isEmpty() ? errors.getFirst() : failures.getFirst();
            last.put("failure", failure(failure, failures.isEmpty(), failure.getTextContent().strip()));
        }
        if (status.equals("SKIPPED")) {
            String message = skipped.getFirst().getAttribute("message");
            last.put("skip", map("reason", message.isEmpty() ? null : message,
                    "details", skipped.getFirst().getTextContent().strip()));
        }
        attempts.add(last);
        return attempts;
    }

    static Map<String, Object> failure(Element xml, boolean error, String stackTrace) {
        return map("kind", error ? "ERROR" : "ASSERTION", "type", xml.getAttribute("type"),
                "message", xml.getAttribute("message"), "stackTrace", stackTrace);
    }

    static List<Test> load(String classSuffix) throws Exception {
        List<Path> reports;
        List<Path> images;
        try (var files = Files.list(DATA.resolve("surefire-reports")); var shots = Files.walk(DATA.resolve("screenshots"))) {
            reports = files.filter(f -> f.toString().endsWith(".xml")).sorted().toList();
            images = shots.filter(f -> f.toString().endsWith(".png")).sorted().toList();
        }
        var tests = new ArrayList<Test>();
        for (Path report : reports) {
            var root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report.toFile()).getDocumentElement();
            for (Element xml : children(root, "testcase")) {
                String className = xml.getAttribute("classname");
                String testName = xml.getAttribute("name");
                String method = testName.replaceAll("[(\\[].*", "");
                // Matches CheckoutTest_pay_2026.png, LoginTest.login.png and SearchTest/filter.png
                var name = Pattern.compile(Pattern.quote(className.substring(className.lastIndexOf('.') + 1)) + "[._/]"
                        + Pattern.quote(method) + "[^A-Za-z0-9].*");
                var screenshots = images.stream()
                        .filter(f -> name.matcher(DATA.resolve("screenshots").relativize(f).toString().replace('\\', '/')).matches())
                        .toList();
                tests.add(new Test(className + classSuffix, testName, method, attempts(xml), screenshots));
            }
        }
        return tests;
    }

    static void send(String run, Test test, Map<String, Object> attempt, List<Path> files) throws Exception {
        String result = json(map("testKey", test.className + "#" + test.name, "className", test.className,
                "methodName", test.method, "displayName", test.name, "attempt", attempt));
        String boundary = "simulator-" + Long.toHexString(System.nanoTime());
        var body = new ByteArrayOutputStream();
        part(body, boundary, "name=\"result\"", "application/json", result.getBytes(StandardCharsets.UTF_8));
        for (Path file : files) {
            part(body, boundary, "name=\"files\"; filename=\"" + file.getFileName() + "\"", "image/png", Files.readAllBytes(file));
        }
        body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        request(run + "/results", "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    static void part(ByteArrayOutputStream out, String boundary, String disposition, String type, byte[] content)
            throws IOException {
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; " + disposition + "\r\nContent-Type: " + type
                + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    static String post(String url, String json) throws Exception {
        return request(url, "application/json", json.getBytes(StandardCharsets.UTF_8));
    }

    static String request(String url, String type, byte[] body) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", type)
                .header("X-Api-Key", KEY).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 300) {
            throw new IOException("The server answered " + response.statusCode() + ": " + response.body());
        }
        return response.body();
    }

    // --- small helpers for XML, JSON and options

    static List<Element> children(Element parent, String tag) {
        var found = new ArrayList<Element>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element e && e.getTagName().equals(tag)) {
                found.add(e);
            }
        }
        return found;
    }

    static String text(Element parent, String tag) {
        var found = children(parent, tag);
        return found.isEmpty() ? null : found.getFirst().getTextContent().strip();
    }

    static Map<String, Object> map(Object... namesAndValues) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            map.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return map;
    }

    static String json(Object value) {
        return switch (value) {
            case null -> "null";
            case Number n -> n.toString();
            case Map<?, ?> m -> "{" + String.join(",", m.entrySet().stream()
                    .map(e -> json(e.getKey()) + ":" + json(e.getValue())).toList()) + "}";
            case List<?> l -> "[" + String.join(",", l.stream().map(Simulator::json).toList()) + "]";
            default -> quote(value.toString());
        };
    }

    static String quote(String text) {
        var out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.append('"').toString();
    }

    static String find(String text, String regex) {
        var matcher = Pattern.compile(regex).matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("Unexpected answer: " + text);
        }
        return matcher.group(1);
    }

    static String option(String[] args, String name, String fallback) {
        int i = List.of(args).indexOf(name);
        return i < 0 ? fallback : args[i + 1];
    }
}
