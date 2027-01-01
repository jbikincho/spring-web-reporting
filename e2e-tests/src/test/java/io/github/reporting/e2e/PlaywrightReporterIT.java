package io.github.reporting.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A Playwright Test project in TypeScript, with the packed reporter installed from its file. Needs Node.js. */
class PlaywrightReporterIT extends RealProjects {

    private static final Path REPORTER = ROOT.resolve("report-playwright");
    private static final Path PROJECT = Path.of("target/playwright-ts").toAbsolutePath();
    private static final Path OLD_PROJECT = Path.of("target/playwright-ts-old").toAbsolutePath();

    /** In "cart", both browsers together: 10 tests. In "api": 3 tests. */
    private static final Map<String, Integer> TOTALS = Map.of("total", 13, "running", 0, "passed", 6, "failed", 3,
            "errors", 1, "skipped", 4, "flaky", 2, "configFailed", 0);

    @BeforeAll
    static void install() throws Exception {
        npm(REPORTER, "npm", "ci");
        npm(REPORTER, "npm", "pack", "--pack-destination", Path.of("target").toAbsolutePath().toString());
        String packed = Path.of("target/report-playwright-0.1.0.tgz").toAbsolutePath().toString();

        copyProject(PROJECT);
        npm(PROJECT, "npm", "ci");
        npm(PROJECT, "npm", "install", "--no-save", packed);
        npm(PROJECT, "npx", "playwright", "install", "chromium", "webkit");

        copyProject(OLD_PROJECT);
        Files.delete(OLD_PROJECT.resolve("package-lock.json"));
        Files.writeString(OLD_PROJECT.resolve("package.json"), "{\"private\": true}");
        npm(OLD_PROJECT, "npm", "install", "--no-save", "@playwright/test@1.42.0", packed);
    }

    @Test
    void everyTestIsReportedOnce() throws Exception {
        playwright(Map.of());

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true", "\"outcome\":\"FAILED\"", "\"framework\":\"PLAYWRIGHT\"",
                "\"expectedTests\":13", "{\"name\":\"Shop\",\"value\":\"demo\"}");
        assertTotals(run, TOTALS);

        String results = read("/runs/1/results");
        String added = details(results, "Cart › adds an item - webkit");
        assertThat(JsonPath.<String>read(added, "$.testKey")).isEqualTo("[webkit] cart.spec.ts › Cart › adds an item");
        assertThat(JsonPath.<String>read(added, "$.className")).isEqualTo("cart.spec.ts");
        assertThat(JsonPath.<String>read(added, "$.container")).isEqualTo("webkit / cart.spec.ts");
        assertThat(JsonPath.<List<String>>read(added, "$.tags")).containsExactly("@smoke");
        assertThat(JsonPath.<String>read(added, "$.attempts[0].stdout.text")).isEqualTo("Adding an item\n");
        assertThat(JsonPath.<String>read(added, "$.attempts[0].stderr.text")).isEqualTo("A warning\n");
        assertThat(extra(added, "issue")).isEqualTo("SHOP-1");
        assertThat(extra(added, "Location")).startsWith("cart.spec.ts:");
        assertThat(extra(added, "Steps")).contains("open the shop (");

        assertThat(attempts(details(results, "Cart › works on the second try - chromium")))
                .containsExactly("FAILED", "PASSED");

        for (String browser : List.of("chromium", "webkit")) {
            String failed = details(results, "Cart › shows the total - " + browser);
            assertThat(attempts(failed)).containsExactly("FAILED", "FAILED");
            assertThat(JsonPath.<String>read(failed, "$.attempts[1].failure.kind")).isEqualTo("ASSERTION");
            assertThat(JsonPath.<String>read(failed, "$.attempts[1].failure.message.text"))
                    .contains("toHaveText", "157", "118").doesNotContain("\u001b");
            assertThat(JsonPath.<String>read(failed, "$.attempts[1].failure.stackTrace.text"))
                    .contains("cart.spec.ts:", "> ");
            assertThat(JsonPath.<List<String>>read(failed, "$.attempts[1].attachments[*].name"))
                    .contains("test-failed-1.png");
            assertThat(image(JsonPath.<List<String>>read(failed,
                    "$.attempts[1].attachments[?(@.contentType == 'image/png')].fileId").getFirst()))
                    .startsWith(0x89, 'P', 'N', 'G');
        }

        String known = details(results, "Cart › accepts vouchers - chromium");
        assertThat(JsonPath.<String>read(known, "$.status")).isEqualTo("PASSED");
        assertThat(JsonPath.<String>read(known, "$.attempts[0].sourceStatus")).isEqualTo("failed");
        assertThat(extra(known, "fail")).isEqualTo("Known bug SHOP-2");

        assertThat(JsonPath.<String>read(details(results, "Cart › ships abroad - chromium"), "$.attempts[0].skip.reason"))
                .isEqualTo("Not in staging");
        assertThat(JsonPath.<String>read(details(results, "Orders › can be created - api"), "$.attempts[0].failure.type"))
                .isEqualTo("TypeError");
        assertThat(JsonPath.<String>read(details(results, "Orders › can be deleted - api"), "$.attempts[0].skip.reason"))
                .isEqualTo("Did not run, because a test or hook before it failed");
    }

    /** The JSON reporter of Playwright and ours see the same execution. */
    @Test
    void importedJsonGivesTheSameCounts() throws Exception {
        playwright(Map.of("JSON_REPORT", "json-report/report.json"));

        String run = imported(PROJECT, "json-report", "test-results");
        assertThat(totals(run)).isEqualTo(totals(read("/runs/1")));
        String imported = get("/api/v1/suites/" + suite + "-import/runs/1/results").body();
        String live = read("/runs/1/results");
        for (String path : List.of("$[*].testKey", "$[*].displayName", "$[*].attempts[*].attachments[*].size")) {
            assertThat(JsonPath.<List<Object>>read(imported, path)).as(path)
                    .containsExactlyInAnyOrderElementsOf(JsonPath.read(live, path));
        }
    }

    @Test
    void shardsShareOneRun() throws Exception {
        playwright(Map.of("REPORT_EXTERNAL_KEY", "build-7"), "--shard=1/2");
        playwright(Map.of("REPORT_EXTERNAL_KEY", "build-7"), "--shard=2/2");
        assertThat(read("/runs/latest")).contains("\"finished\":false");

        post("/runs/finish?externalKey=build-7");

        String run = read("/runs/latest");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, TOTALS);
        assertThat(JsonPath.<Integer>read(read("/runs"), "$.totalItems")).isEqualTo(1);
    }

    @Test
    void oldestSupportedVersion() throws Exception {
        playwright(OLD_PROJECT, Map.of(), "--project=api");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 3, "failed", 1, "errors", 1, "skipped", 2));
    }

    /** Playwright announces a run for "--list" too, but executes nothing. */
    @Test
    void listingTheTestsReportsNothing() throws Exception {
        assertThat(playwright(Map.of(), "--list")).contains("Total: 13 tests").doesNotContain("[test-report]");

        assertThat(get("/api/v1/suites/" + suite + "/runs/latest").statusCode()).isEqualTo(404);
    }

    @Test
    void testsAfterAnEarlyStopAreSkipped() throws Exception {
        playwright(Map.of(), "--max-failures=1", "--workers=1");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 13, "running", 0, "failed", 1));
        assertThat(read("/runs/1/results")).contains("The run ended before this test started");
    }

    @Test
    void failedGlobalSetupDoesNotLookLikeAnEmptyRun() throws Exception {
        playwright(Map.of("BROKEN_SETUP", "true"));

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true", "\"outcome\":\"FAILED\"");
        assertTotals(run, Map.of("total", 0, "configFailed", 1));
        assertThat(read("/runs/1/results")).contains("The test environment is not available");
    }

    @Test
    void interruptedRunKeepsItsFailuresAndIsNotFinished() throws Exception {
        Path log = PROJECT.resolve("interrupted.log");
        var process = start(PROJECT, Map.of("WAIT", "true"), List.of("--project=api", "--retries=0", "--workers=1"), log);
        try {
            // The failure is in the database while the last test is still running.
            for (int i = 0; i < 300 && !isLastTestRunning(); i++) {
                Thread.sleep(200);
            }
            assertTotals(read("/runs/1"), Map.of("failed", 1, "running", 1));

            new ProcessBuilder("kill", "-INT", String.valueOf(process.pid())).start().waitFor();
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        } finally {
            process.destroyForcibly();
        }
        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":false");
        assertTotals(run, Map.of("failed", 1, "running", 0));
    }

    @Test
    void videosAndTracesAreNotStoredUnlessSwitchedOn() throws Exception {
        playwright(Map.of("VIDEO", "true"), "--project=chromium", "--grep=total", "--retries=0");

        String failed = details(read("/runs/1/results"), "Cart › shows the total - chromium");
        assertThat(JsonPath.<List<String>>read(failed, "$.attempts[0].attachments[*].name"))
                .contains("test-failed-1.png").noneMatch(name -> name.matches(".*\\.(webm|zip)"));
        assertThat(JsonPath.<List<String>>read(failed, "$.attempts[0].missingAttachments"))
                .contains("trace.zip (traces are not stored)")
                .anyMatch(name -> name.endsWith(".webm (videos are not stored)"));
        assertThat(read("/runs/1")).contains("\"finished\":true");
    }

    @Test
    void videosAndTracesAreStoredWhenSwitchedOn() throws Exception {
        String usual = url;
        String other = "http://localhost:" + freePort();
        var server = startServer(other, Map.of("REPORT_ACCEPT_VIDEOS", "true", "REPORT_ACCEPT_TRACES", "true"));
        try {
            url = other;
            playwright(Map.of("VIDEO", "true"), "--project=chromium", "--grep=total", "--retries=0");

            String failed = details(read("/runs/1/results"), "Cart › shows the total - chromium");
            assertThat(JsonPath.<List<String>>read(failed, "$.attempts[0].missingAttachments")).isEmpty();
            assertStored(failed, "video/webm", ".webm", 0x1A, 0x45, 0xDF, 0xA3);
            assertStored(failed, "application/zip", "trace.zip", 'P', 'K', 3, 4);
        } finally {
            url = usual;
            server.destroy();
            server.waitFor(20, TimeUnit.SECONDS);
        }
    }

    /** 50 MB is the limit for one file. The rest of the result must not get lost with a larger one. */
    @Test
    void onlyTheTooLargeFileIsLeftOut() throws Exception {
        playwright(Map.of("LARGE_FILES", "true"), "--project=api", "--grep=large files");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 1, "passed", 1));
        String test = details(read("/runs/1/results"), "has large files - api");
        assertThat(JsonPath.<List<String>>read(test, "$.attempts[0].attachments[*].name"))
                .containsExactly("allowed.bin", "small.txt");
        assertThat(JsonPath.<List<Integer>>read(test, "$.attempts[0].attachments[*].size"))
                .containsExactly(50 * 1024 * 1024, 5);
        assertThat(JsonPath.<List<String>>read(test, "$.attempts[0].missingAttachments"))
                .containsExactly("too-large.bin (too large)");
    }

    @Test
    void testsRunNormallyWithoutTheServer() throws Exception {
        String withoutReporting = playwright(Map.of("REPORT_URL", ""), "--project=api");
        String withoutServer = playwright(Map.of("REPORT_URL", "http://localhost:" + freePort()), "--project=api");

        assertThat(withoutReporting).contains("1 failed", "1 skipped", "1 did not run").doesNotContain("[test-report]");
        assertThat(withoutServer).contains("1 failed", "1 skipped", "1 did not run", "[test-report] WARNING");
    }

    // --- helpers

    /** The first test failed, the second was skipped because of it, and the third is running. */
    private boolean isLastTestRunning() throws Exception {
        var run = get("/api/v1/suites/" + suite + "/runs/1");
        if (run.statusCode() != 200) {
            return false;
        }
        Map<String, Integer> totals = JsonPath.read(run.body(), "$.totals");
        return totals.get("failed") == 1 && totals.get("skipped") == 1 && totals.get("running") == 1;
    }

    /** The file arrives complete, and as a download that the browser does not try to show. */
    private static void assertStored(String result, String type, String name, int... start) throws Exception {
        List<Map<String, Object>> files = JsonPath.read(result,
                "$.attempts[0].attachments[?(@.contentType == '" + type + "')]");
        assertThat(files).as(type).hasSize(1);
        assertThat((String) files.getFirst().get("name")).endsWith(name);
        var download = download((String) files.getFirst().get("fileId"));
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).startsWith(start).hasSize(((Number) files.getFirst().get("size")).intValue());
        assertThat(download.headers().firstValue("Content-Type")).contains("application/octet-stream");
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment");
    }

    private String playwright(Map<String, String> environment, String... options) throws Exception {
        return playwright(PROJECT, environment, options);
    }

    private String playwright(Path project, Map<String, String> environment, String... options) throws Exception {
        Path log = project.resolve("output.log");
        var process = start(project, environment, List.of(options), log);
        if (!process.waitFor(3, TimeUnit.MINUTES)) {
            process.destroyForcibly();
        }
        return Files.readString(log);
    }

    private Process start(Path project, Map<String, String> environment, List<String> options, Path log)
            throws IOException {
        var command = new ArrayList<>(List.of("node", "node_modules/@playwright/test/cli.js", "test"));
        command.addAll(options);
        var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        var all = new HashMap<>(Map.of("REPORT_URL", url, "REPORT_SUITE", suite, "REPORT_API_KEY", KEY));
        all.putAll(environment);
        builder.environment().putAll(all);
        return builder.start();
    }

    private static void copyProject(Path target) throws IOException {
        Path source = ROOT.resolve("e2e-tests/projects/playwright-ts");
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(f -> Files.isRegularFile(f) && !f.toString().contains("node_modules")).toList()) {
                Path copy = target.resolve(source.relativize(file));
                Files.createDirectories(copy.getParent());
                Files.write(copy, Files.readAllBytes(file));
            }
        }
    }

    private static void npm(Path folder, String... command) throws Exception {
        Path log = Path.of("target/npm.log").toAbsolutePath();
        var process = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        assertThat(process.waitFor(5, TimeUnit.MINUTES)).isTrue();
        assertThat(process.exitValue()).as(String.join(" ", command) + "\n" + Files.readString(log)).isZero();
    }

    private static String extra(String result, String name) {
        List<String> values = JsonPath.read(result, "$.extra[?(@.name == '" + name + "')].value");
        assertThat(values).as(name).hasSize(1);
        return values.getFirst();
    }
}
