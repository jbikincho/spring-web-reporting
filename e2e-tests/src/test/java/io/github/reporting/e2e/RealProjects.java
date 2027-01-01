package io.github.reporting.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mongodb.MongoDBContainer;

/** Runs real Maven projects that report to the packaged server. */
abstract class RealProjects {

    static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final String JAVA = ProcessHandle.current().info().command().orElseThrow();
    static final String KEY = "e2e-key";

    private static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0.40");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static Process server;
    static String url;

    @TempDir
    Path work;

    /** The listeners that the test projects use. */
    private final List<String> listeners;
    final String suite = "suite-" + UUID.randomUUID();

    RealProjects(String... listeners) {
        this.listeners = List.of(listeners);
    }

    @BeforeAll
    static void startServer() throws Exception {
        MONGO.start();
        url = "http://localhost:" + freePort();
        server = startServer(url, Map.of());
    }

    /** Starts one more server with the same database. */
    static Process startServer(String url, Map<String, String> environment) throws Exception {
        var builder = new ProcessBuilder(JAVA, "-jar", ROOT.resolve("report-server/target/report-server.jar").toString(),
                "--server.port=" + URI.create(url).getPort(), "--report.api-keys=" + KEY,
                "--spring.mongodb.uri=" + MONGO.getReplicaSetUrl("reports"))
                .redirectErrorStream(true).redirectOutput(Path.of("target/server-" + URI.create(url).getPort() + ".log").toFile());
        builder.environment().putAll(environment);
        var process = builder.start();
        for (int i = 0; i < 120; i++) {
            try {
                var health = HttpRequest.newBuilder(URI.create(url + "/actuator/health")).build();
                if (HTTP.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    return process;
                }
            } catch (IOException e) {
                // Not listening yet.
            }
            Thread.sleep(500);
        }
        process.destroy();
        throw new IllegalStateException("The server did not start, see target/server-*.log");
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (server != null) {
            server.destroy();
            server.waitFor(20, TimeUnit.SECONDS);
        }
        MONGO.stop();
    }

    // --- helpers

    List<String> reporting() {
        return List.of("-Dreport.url=" + url, "-Dreport.suite=" + suite);
    }

    /** Runs the tests of a project and returns the output of Maven. */
    String maven(String project, List<String> reporting, String... options) throws Exception {
        Path copy = copy(project);
        var command = new ArrayList<>(List.of(ROOT.resolve("mvnw").toString(), "-B", "test",
                "-Dreporter.classpath=" + reporterJars(), "-Dreporter.junit=" + jar("report-junit")));
        command.addAll(reporting);
        command.addAll(List.of(options));
        String output = run(copy, command, Map.of());
        assertThat(output).as("the tests were started").contains("T E S T S");
        return output;
    }

    /** Runs the tests of a project with Gradle, which passes environment variables to the tests, but not -D options. */
    String gradle(String project, String framework) throws Exception {
        Path copy = copy(project, "gradle");
        return run(copy, List.of("sh", "gradlew", "--no-daemon", "--console=plain", "test", "--info",
                "-Pframework=" + framework, "-PreporterClasspath=" + reporterJars()),
                Map.of("REPORT_URL", url, "REPORT_SUITE", suite));
    }

    /** Copies projects to a new folder. Later ones are added to the first. */
    private Path copy(String... projects) throws IOException {
        Path copy = work.resolve(projects[0] + "-" + UUID.randomUUID());
        for (String project : projects) {
            Path source = ROOT.resolve("e2e-tests/projects/" + project);
            try (var files = Files.walk(source)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Path target = copy.resolve(source.relativize(file));
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target);
                }
            }
        }
        return copy;
    }

    private String reporterJars() throws IOException {
        var jars = new ArrayList<>(List.of(jar("report-client").toString()));
        for (String listener : listeners) {
            jars.add(jar(listener).toString());
        }
        return String.join(",", jars);
    }

    private static String run(Path folder, List<String> command, Map<String, String> environment) throws Exception {
        Path log = folder.resolve("build.log");
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().putAll(environment);
        builder.environment().put("REPORT_API_KEY", KEY);
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        // Selenium would send usage statistics.
        builder.environment().put("SE_AVOID_STATS", "true");
        var process = builder.start();
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.destroyForcibly();
        }
        return Files.readString(log);
    }

    private static Path jar(String module) throws IOException {
        try (var files = Files.list(ROOT.resolve(module + "/target"))) {
            return files.filter(f -> f.getFileName().toString().matches(module + "-[0-9].*\\.jar")).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Run this with \"mvnw verify\" from the main folder"));
        }
    }

    static String summary(String output) {
        return output.lines().filter(line -> line.matches("\\[ERROR] Tests run: \\d+, .*\\d+")).reduce((a, b) -> b)
                .orElseThrow();
    }

    static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    static HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    String read(String path) throws Exception {
        var response = get("/api/v1/suites/" + suite + path);
        assertThat(response.statusCode()).as(path + " " + response.body()).isEqualTo(200);
        return response.body();
    }

    void post(String path) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/api/v1/suites/" + suite + path))
                .header("X-Api-Key", KEY).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
    }

    /** Imports the report files of a build into another suite, as a ZIP file, and returns the run. */
    String imported(Path folder, String... names) throws Exception {
        Path zip = work.resolve("reports.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)); var files = Files.walk(folder)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(f -> Stream.of(names).anyMatch(f.toString()::contains)).toList()) {
                out.putNextEntry(new ZipEntry(folder.relativize(file).toString()));
                Files.copy(file, out);
            }
        }
        var body = new ByteArrayOutputStream();
        body.write("--cut\r\nContent-Disposition: form-data; name=\"results\"; filename=\"reports.zip\"\r\n\r\n".getBytes());
        Files.copy(zip, body);
        body.write("\r\n--cut--\r\n".getBytes());
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/api/v1/suites/" + suite + "-import/imports"))
                .header("X-Api-Key", KEY).header("Content-Type", "multipart/form-data; boundary=cut")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return response.body();
    }

    static Map<String, Integer> totals(String run) {
        return JsonPath.read(run, "$.totals");
    }

    String result(String results, String method) throws Exception {
        List<String> ids = JsonPath.read(results, "$[?(@.methodName == '" + method + "')].id");
        assertThat(ids).as(method).hasSize(1);
        return read("/runs/1/results/" + ids.getFirst());
    }

    static void assertTotals(String run, Map<String, Integer> expected) {
        assertThat(JsonPath.<Map<String, Integer>>read(run, "$.totals")).containsAllEntriesOf(expected);
    }

    /** Number of screenshots of each test and configuration method, by the beginning of its name. */
    Map<String, Integer> screenshots(Function<String, String> shortName) throws Exception {
        var screenshots = new TreeMap<String, Integer>();
        for (String id : JsonPath.<List<String>>read(read("/runs/1/results"), "$[*].id")) {
            String result = read("/runs/1/results/" + id);
            List<String> files = JsonPath.read(result, "$.attempts[0].attachments[*].fileId");
            screenshots.put(shortName.apply(JsonPath.read(result, "$.displayName")), files.size());
            for (String file : files) {
                assertThat(image(file)).startsWith(0x89, 'P', 'N', 'G').hasSizeGreaterThan(1000);
            }
        }
        return screenshots;
    }

    String details(String results, String displayName) throws Exception {
        List<String> ids = JsonPath.read(results, "$[?(@.displayName == '" + displayName + "')].id");
        assertThat(ids).as(displayName).hasSize(1);
        return read("/runs/1/results/" + ids.getFirst());
    }

    static List<String> attempts(String result) {
        return JsonPath.read(result, "$.attempts[*].status");
    }

    static byte[] image(String fileId) throws Exception {
        return download(fileId).body();
    }

    static HttpResponse<byte[]> download(String fileId) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url + "/api/v1/files/" + fileId)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }
}
