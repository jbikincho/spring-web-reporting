package io.github.reporting.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Function;

import com.sun.net.httpserver.HttpServer;
import io.github.reporting.client.TestAttempt.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class RunReporterTest {

    private record Request(String path, String body) {
    }

    private record Answer(int status, String body, int delayMs) {
        static final Answer STORED = new Answer(200, "{\"stored\":true}", 0);
    }

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile Function<Request, Answer> behaviour = request -> Answer.STORED;
    private HttpServer server;
    private int port;

    @BeforeEach
    void startServer() throws IOException {
        server = listen(0);
        port = server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void failureIsSentBeforeReportReturns() {
        behaviour = request -> new Answer(200, "{\"stored\":true}", request.path.endsWith("/results") ? 300 : 0);
        var reporter = start(Map.of(), new RunReporter.Timing());

        reporter.report(failed("a"));

        assertThat(results()).hasSize(1);
        reporter.close(true);
        assertThat(paths()).endsWith("/api/v1/suites/demo/runs/7/finish");
    }

    @Test
    void slowServerDelaysOnlyOneFailure() {
        behaviour = request -> new Answer(200, "{\"stored\":true}", request.path.endsWith("/results") ? 2000 : 0);
        var timing = new RunReporter.Timing();
        timing.waitForFailure = Duration.ofMillis(200);
        var reporter = start(Map.of(), timing);

        long start = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            reporter.report(failed("t" + i));
        }

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1500));
        reporter.close(true);
        assertThat(results()).hasSize(10);
    }

    @Test
    void resultsAreSentWhenTheServerComesBack() throws Exception {
        server.stop(0);
        var timing = new RunReporter.Timing();
        timing.longestPause = Duration.ofMillis(300);
        var reporter = start(Map.of(), timing);
        reporter.report(failed("a"));
        reporter.report(new TestAttempt("b", 1, Status.PASSED));
        Thread.sleep(500);

        server = listen(port);
        reporter.close(true);

        assertThat(results()).hasSize(2);
        assertThat(paths()).endsWith("/api/v1/suites/demo/runs/7/finish");
    }

    @Test
    void temporaryErrorIsRetried() {
        behaviour = request -> request.path.endsWith("/results") && results().size() < 3
                ? new Answer(503, "", 0) : Answer.STORED;
        var reporter = start(Map.of(), new RunReporter.Timing());

        reporter.report(failed("a"));
        reporter.close(true);

        assertThat(results()).hasSize(3);
        assertThat(paths()).endsWith("/api/v1/suites/demo/runs/7/finish");
    }

    @Test
    void missingServerNeverBlocksTheTests() {
        server.stop(0);
        var reporter = start(Map.of(), new RunReporter.Timing());

        long start = System.nanoTime();
        for (int i = 0; i < 100; i++) {
            reporter.report(failed("t" + i));
        }
        reporter.close(true);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(6));
    }

    @Test
    void wrongKeyIsReportedOnceAndNothingElseIsTried() {
        behaviour = request -> new Answer(401, "{}", 0);
        var reporter = start(Map.of(), new RunReporter.Timing());

        reporter.report(failed("a"));
        reporter.close(true);

        assertThat(requests).hasSize(1);
    }

    @Test
    void runIsNotFinishedWhenAResultIsLost() {
        behaviour = request -> request.path.endsWith("/results") ? new Answer(400, "{}", 0) : Answer.STORED;
        var reporter = start(Map.of(), new RunReporter.Timing());

        reporter.report(failed("a"));
        reporter.close(true);

        assertThat(paths()).noneMatch(path -> path.endsWith("/finish"));
    }

    @Test
    void onlyTheLargestPartsAreLeftOut() {
        behaviour = request -> request.body.contains("LONG OUTPUT") || request.body.contains("VIDEO")
                ? new Answer(413, "{}", 0) : Answer.STORED;
        var reporter = start(Map.of(), new RunReporter.Timing());

        reporter.report(failed("a").stdout("LONG OUTPUT")
                .attachments(List.of(new Attachment("video.webm", "video/webm", "VIDEO".repeat(10_000).getBytes()),
                        new Attachment("a.png", "image/png", "PICTURE".getBytes()))));
        reporter.close(true);

        assertThat(results()).hasSize(3);
        assertThat(results().get(2).body).contains("PICTURE", "video.webm (too large)", "standard output (too large)",
                "stackTrace").doesNotContain("a.png (too large)");
        assertThat(paths()).endsWith("/api/v1/suites/demo/runs/7/finish");
    }

    @Test
    void finishDependsOnTheSettings() {
        assertThat(finishes(Map.of(), true)).isTrue();
        assertThat(finishes(Map.of(), false)).as("process ended in a test").isFalse();
        assertThat(finishes(Map.of("report.externalKey", "build-7"), true)).as("shared run").isFalse();
        assertThat(finishes(Map.of("report.externalKey", "build-7", "report.finish", "true"), true)).isTrue();
        assertThat(finishes(Map.of("report.finish", "false"), true)).isFalse();
    }

    @Test
    void heartbeatIsSentWhileTestsRun() throws Exception {
        var timing = new RunReporter.Timing();
        timing.heartbeat = Duration.ofMillis(50);
        var reporter = start(Map.of(), timing);
        Thread.sleep(500);
        reporter.close(true);

        assertThat(paths()).contains("/api/v1/suites/demo/runs/7/heartbeat");
    }

    @Test
    void interruptedTestStillWaitsAndStaysInterrupted() {
        behaviour = request -> new Answer(200, "{\"stored\":true}", request.path.endsWith("/results") ? 200 : 0);
        var reporter = start(Map.of(), new RunReporter.Timing());

        Thread.currentThread().interrupt();
        reporter.report(failed("a"));

        assertThat(Thread.interrupted()).isTrue();
        assertThat(results()).hasSize(1);
        reporter.close(true);
    }

    @Test
    void settingsComeFromPropertiesOrEnvironment() {
        var environment = Map.of("REPORT_URL", "http://env/", "REPORT_SUITE", "env-suite", "REPORT_API_KEY", "secret",
                "REPORT_EXTERNAL_KEY", "build-7", "REPORT_META", "Branch=main;Browser=Chrome 129");
        var settings = ReportSettings.load(Map.of("report.suite", "demo")::get, environment::get).orElseThrow();

        assertThat(settings.url).isEqualTo("http://env");
        assertThat(settings.suite).isEqualTo("demo");
        assertThat(settings.apiKey).isEqualTo("secret");
        assertThat(settings.externalKey).isEqualTo("build-7");
        assertThat(settings.meta).containsExactly(Map.entry("Branch", "main"), Map.entry("Browser", "Chrome 129"));
        assertThat(ReportSettings.load(name -> null, name -> null)).isEmpty();
    }

    @Test
    void jsonIsEscaped() {
        assertThat(Json.write(List.of("a\"b\\c\n\u0001ż", 1, true, Map.of())))
                .isEqualTo("[\"a\\\"b\\\\c\\u000a\\u0001ż\",1,true,{}]");
    }

    // --- helpers

    private HttpServer listen(int onPort) throws IOException {
        var http = HttpServer.create(new InetSocketAddress("localhost", onPort), 0);
        http.setExecutor(Executors.newCachedThreadPool());
        http.createContext("/", exchange -> {
            var request = new Request(exchange.getRequestURI().getPath(),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            requests.add(request);
            var answer = behaviour.apply(request);
            if (request.path.endsWith("/runs") && answer.status == 200) {
                answer = new Answer(201, "{\"suiteName\":\"demo\",\"runIndex\":7}", 0);
            }
            pause(answer.delayMs);
            byte[] body = answer.body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer.status, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.start();
        return http;
    }

    private static void pause(int millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private RunReporter start(Map<String, String> properties, RunReporter.Timing timing) {
        var all = new HashMap<>(Map.of("report.url", "http://localhost:" + port, "report.suite", "demo"));
        all.putAll(properties);
        return RunReporter.start(ReportSettings.load(all::get, name -> null).orElseThrow(), "JUNIT", 1, timing);
    }

    private boolean finishes(Map<String, String> properties, boolean complete) {
        requests.clear();
        start(properties, new RunReporter.Timing()).close(complete);
        return paths().stream().anyMatch(path -> path.endsWith("/finish"));
    }

    private static TestAttempt failed(String key) {
        return new TestAttempt(key, 1, Status.FAILED).failure(new AssertionError("no"));
    }

    private List<Request> results() {
        return requests.stream().filter(request -> request.path.endsWith("/results")).toList();
    }

    private List<String> paths() {
        return requests.stream().map(Request::path).toList();
    }
}
