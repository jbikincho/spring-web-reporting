package io.github.reporting.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mongodb.MongoDBContainer;

/** Real Maven projects report to the packaged server. */
class JUnitProjectsIT {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final String JAVA = ProcessHandle.current().info().command().orElseThrow();
    private static final String KEY = "e2e-key";

    private static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0.40");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static Process server;
    private static String url;

    @TempDir
    Path work;

    private final String suite = "suite-" + UUID.randomUUID();

    @BeforeAll
    static void startServer() throws Exception {
        MONGO.start();
        url = "http://localhost:" + freePort();
        var builder = new ProcessBuilder(JAVA, "-jar", ROOT.resolve("report-server/target/report-server.jar").toString(),
                "--server.port=" + URI.create(url).getPort(), "--report.api-keys=" + KEY,
                "--spring.mongodb.uri=" + MONGO.getReplicaSetUrl("reports"))
                .redirectErrorStream(true).redirectOutput(Path.of("target/server.log").toFile());
        server = builder.start();
        for (int i = 0; i < 120; i++) {
            try {
                if (get("/actuator/health").statusCode() == 200) {
                    return;
                }
            } catch (IOException e) {
                // Not listening yet.
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("The server did not start, see target/server.log");
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (server != null) {
            server.destroy();
            server.waitFor(20, TimeUnit.SECONDS);
        }
        MONGO.stop();
    }

    @ParameterizedTest(name = "JUnit {0}, Surefire {1}")
    @CsvSource({"6.1.3, 3.7.0", "5.14.5, 3.5.4", "5.10.5, 3.2.5", "5.10.5, 2.22.2"})
    void everyTestIsReportedOnce(String junit, String surefire) throws Exception {
        maven("junit", reporting(), "-Djunit.version=" + junit, "-Dsurefire.version=" + surefire);

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true", "\"outcome\":\"FAILED\"", "\"framework\":\"JUNIT\"");
        assertTotals(run, Map.of("total", 16, "running", 0, "passed", 6, "failed", 4, "errors", 2, "skipped", 6,
                "flaky", 0, "configFailed", 1));
        assertThat(JsonPath.<Integer>read(read("/runs"), "$.totalItems")).isEqualTo(1);
    }

    @Test
    void detailsOfTests() throws Exception {
        maven("junit", reporting(), "-Dreport.meta=Branch=main;Browser=none", "-Dreport.title=Shop tests");

        assertThat(read("/runs/1")).contains("\"title\":\"Shop tests\"", "{\"name\":\"Branch\",\"value\":\"main\"}");
        String results = read("/runs/1/results");
        assertThat(JsonPath.<List<String>>read(results, "$[?(@.className == 'shop.CartTest')].displayName"))
                .contains("addsItem()", "quantity(int) [1] 1", "dynamic() red");
        assertThat(JsonPath.<List<String>>read(results, "$[?(@.className == 'shop.CartTest$WhenEmpty')].displayName"))
                .containsExactly("shows a hint");

        String passed = result(results, "addsItem");
        assertThat(JsonPath.<String>read(passed, "$.attempts[0].stdout.text")).isEqualTo("Adding an item\n");
        assertThat(JsonPath.<String>read(passed, "$.attempts[0].stderr.text")).isEqualTo("A warning\n");
        assertThat(JsonPath.<List<String>>read(passed, "$.tags")).containsExactly("smoke");

        String failed = result(results, "totalIsWrong");
        assertThat(JsonPath.<String>read(failed, "$.attempts[0].failure.kind")).isEqualTo("ASSERTION");
        assertThat(JsonPath.<String>read(failed, "$.attempts[0].failure.message.text"))
                .isEqualTo("Cart total ==> expected: <118> but was: <157>");
        assertThat(JsonPath.<String>read(failed, "$.attempts[0].failure.stackTrace.text"))
                .contains("at shop.CartTest.totalIsWrong(CartTest.java:");
        assertThat(JsonPath.<Integer>read(failed, "$.attempts[0].attachments[0].size")).isEqualTo(3);
        assertThat(JsonPath.<List<String>>read(failed, "$.extra[*].name")).containsExactly("browser");

        assertThat(JsonPath.<String>read(result(results, "breaks"), "$.attempts[0].failure.kind")).isEqualTo("ERROR");
        assertThat(JsonPath.<String>read(result(results, "later"), "$.attempts[0].skip.reason"))
                .isEqualTo("Waiting for the new API");
        assertThat(JsonPath.<String>read(result(results, "onlyInStaging"), "$.attempts[0].skip.reason"))
                .contains("Not in staging");
        assertThat(JsonPath.<List<String>>read(results, "$[?(@.configMethod == true)].displayName"))
                .containsExactly("BrokenSetupTest (setup or cleanup)");
    }

    @ParameterizedTest(name = "JUnit {0}, Surefire {1}")
    @CsvSource({"6.1.3, 3.7.0", "5.10.5, 3.2.5"})
    void rerunsAreAttemptsOfTheSameTest(String junit, String surefire) throws Exception {
        maven("junit", reporting(), "-Dsurefire.rerunFailingTestsCount=2", "-Djunit.version=" + junit,
                "-Dsurefire.version=" + surefire);

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 16, "passed", 7, "failed", 3, "flaky", 1, "configFailed", 1));
        String results = read("/runs/1/results");
        assertThat(JsonPath.<List<String>>read(result(results, "flaky"), "$.attempts[*].status"))
                .containsExactly("FAILED", "PASSED");
        assertThat(JsonPath.<List<String>>read(result(results, "breaks"), "$.attempts[*].status"))
                .containsExactly("FAILED", "FAILED", "FAILED");
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void severalProcessesShareOneRun(boolean reuseForks) throws Exception {
        maven("junit", reporting(), "-DforkCount=2", "-DreuseForks=" + reuseForks, "-Dreport.externalKey=build-7");

        // Not always run 1: when two processes start it at once, one of the two numbers is skipped.
        assertThat(read("/runs/latest")).contains("\"finished\":false");
        post("/runs/finish?externalKey=build-7");

        String run = read("/runs/latest");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 16, "passed", 6, "failed", 4, "skipped", 6, "configFailed", 1));
        assertThat(JsonPath.<Integer>read(read("/runs"), "$.totalItems")).isEqualTo(1);
    }

    @Test
    void failuresBeforeACrashAreSaved() throws Exception {
        maven("junit", reporting(), "-Dtest=CrashTest", "-DargLine=-Dcrash=true");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":false");
        assertTotals(run, Map.of("failed", 1));
        assertThat(JsonPath.<String>read(result(read("/runs/1/results"), "failsJustBefore"),
                "$.attempts[0].failure.message.text")).isEqualTo("Saved before the crash");
    }

    @Test
    void testsRunNormallyWithoutTheServer() throws Exception {
        String withoutReporting = maven("junit", List.of());
        long start = System.nanoTime();
        String withoutServer = maven("junit", List.of("-Dreport.url=http://localhost:" + freePort(), "-Dreport.suite=x"));

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(40));
        assertThat(summary(withoutServer)).isEqualTo(summary(withoutReporting));
        assertThat(withoutReporting).doesNotContain("[test-report]");
        assertThat(withoutServer).contains("[test-report] WARNING");
    }

    @ParameterizedTest(name = "JUnit {0}")
    @ValueSource(strings = {"6.1.3", "5.10.5"})
    void failuresInTheBrowserHaveScreenshots(String junit) throws Exception {
        maven("playwright", reporting(), "-Djunit.version=" + junit);

        assertTotals(read("/runs/1"), Map.of("total", 11, "passed", 2, "failed", 9));
        String results = read("/runs/1/results");
        var screenshots = new TreeMap<String, Integer>();
        for (String id : JsonPath.<List<String>>read(results, "$[*].id")) {
            String result = read("/runs/1/results/" + id);
            List<String> files = JsonPath.read(result, "$.attempts[0].attachments[*].fileId");
            screenshots.put(JsonPath.read(result, "$.displayName"), files.size());
            for (String file : files) {
                byte[] image = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/api/v1/files/" + file)).build(),
                        HttpResponse.BodyHandlers.ofByteArray()).body();
                assertThat(image).startsWith(0x89, 'P', 'N', 'G').hasSizeGreaterThan(1000);
            }
        }
        var byTest = new TreeMap<String, Integer>();
        screenshots.forEach((name, count) -> byTest.put(name.replaceAll("\\(.*\\[", " [").replaceAll("].*|\\(.*", ""), count));
        assertThat(byTest).containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                Map.entry("headingIsShown", 0), Map.entry("paymentIsAccepted", 1), Map.entry("cartIsEmpty", 1),
                // @BeforeEach fails
                Map.entry("afterLogin", 1), Map.entry("payAfterLogin [1", 1), Map.entry("payAfterLogin [2", 1),
                // @AfterEach fails. When the test failed before, its own screenshot is enough.
                Map.entry("onlyCleanupFails", 1), Map.entry("testAndCleanupFail", 1),
                Map.entry("heading [1", 0), Map.entry("heading [2", 1), Map.entry("twoBrowsers", 2)));
    }

    // --- helpers

    private List<String> reporting() {
        return List.of("-Dreport.url=" + url, "-Dreport.suite=" + suite);
    }

    /** Runs the tests of a project and returns the output of Maven. */
    private String maven(String project, List<String> reporting, String... options) throws Exception {
        Path copy = work.resolve(project + "-" + UUID.randomUUID());
        try (var files = Files.walk(ROOT.resolve("e2e-tests/projects/" + project))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path target = copy.resolve(ROOT.resolve("e2e-tests/projects/" + project).relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }
        Path client = jar("report-client");
        Path junit = jar("report-junit");
        var command = new ArrayList<>(List.of(ROOT.resolve("mvnw").toString(), "-B", "test",
                "-Dreporter.classpath=" + client + "," + junit, "-Dreporter.junit=" + junit));
        command.addAll(reporting);
        command.addAll(List.of(options));
        Path log = copy.resolve("maven.log");
        var builder = new ProcessBuilder(command).directory(copy.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().put("REPORT_API_KEY", KEY);
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        var process = builder.start();
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.destroyForcibly();
        }
        String output = Files.readString(log);
        assertThat(output).as("the tests were started").contains("T E S T S");
        return output;
    }

    private static Path jar(String module) throws IOException {
        try (var files = Files.list(ROOT.resolve(module + "/target"))) {
            return files.filter(f -> f.getFileName().toString().matches(module + "-[0-9].*\\.jar")).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Run this with \"mvnw verify\" from the main folder"));
        }
    }

    private static String summary(String output) {
        return output.lines().filter(line -> line.matches("\\[ERROR] Tests run: \\d+, .*\\d+")).reduce((a, b) -> b)
                .orElseThrow();
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String read(String path) throws Exception {
        var response = get("/api/v1/suites/" + suite + path);
        assertThat(response.statusCode()).as(path + " " + response.body()).isEqualTo(200);
        return response.body();
    }

    private void post(String path) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/api/v1/suites/" + suite + path))
                .header("X-Api-Key", KEY).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
    }

    private String result(String results, String method) throws Exception {
        List<String> ids = JsonPath.read(results, "$[?(@.methodName == '" + method + "')].id");
        assertThat(ids).as(method).hasSize(1);
        return read("/runs/1/results/" + ids.getFirst());
    }

    private static void assertTotals(String run, Map<String, Integer> expected) {
        assertThat(JsonPath.<Map<String, Integer>>read(run, "$.totals")).containsAllEntriesOf(expected);
    }
}
