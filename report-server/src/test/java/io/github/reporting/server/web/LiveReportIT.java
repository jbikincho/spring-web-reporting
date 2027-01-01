package io.github.reporting.server.web;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.jayway.jsonpath.JsonPath;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.options.AriaRole;
import io.github.reporting.server.MongoTestConfiguration;
import io.github.reporting.server.ServerTest;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/** The report pages in a real browser, with results that arrive while the page is open. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "report.api-keys=" + ServerTest.API_KEY)
@Import(MongoTestConfiguration.class)
class LiveReportIT {

    private static Playwright playwright;
    private static Browser browser;

    @LocalServerPort
    int port;

    @Autowired
    MongoTemplate mongo;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String suite = "suite-" + UUID.randomUUID();
    private final List<String> browserErrors = new ArrayList<>();
    private Page page;

    @BeforeAll
    static void startBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch();
    }

    @AfterAll
    static void stopBrowser() {
        playwright.close();
    }

    @BeforeEach
    void openTab() {
        page = browser.newPage();
        page.onPageError(browserErrors::add);
        page.onConsoleMessage(m -> {
            if (m.type().equals("error")) {
                browserErrors.add(m.text());
            }
        });
    }

    @AfterEach
    void closeTab() {
        page.close();
        assertThat(browserErrors).isEmpty();
    }

    @Test
    void failureAppearsWithinThreeSecondsWithoutReloading() throws Exception {
        startRun("{\"framework\":\"JUNIT\",\"expectedTests\":3}");
        page.navigate(url("/suites/" + suite + "/runs/1"));
        page.evaluate("window.notReloaded = true");
        assertThat(page.locator(".status")).hasText("In progress");
        assertThat(page.locator(".verdict")).hasText("Waiting for the first result");

        send("com.acme.LoginTest", "login", 1, "FAILED", "Wrong password");

        assertThat(test("login")).isVisible(within(3000));
        assertThat(page.locator(".verdict")).hasText("1 test failed so far");
        assertThat(page.locator(".verdict-sub")).containsText("1 of 3 tests done.");
        // Opened by itself, with the details loaded.
        assertThat(test("login").locator(".failure-msg")).hasText("Wrong password");
        assertThat(test("login").locator(".trace .fr-own")).hasText("\tat com.acme.LoginTest.login(LoginTest.java:1)");
        assertThat(test("login").locator(".trace pre").innerText().lines()).containsExactly("java.lang.AssertionError",
                "\tat org.junit.Assert.fail(Assert.java:1)", "\tat com.acme.LoginTest.login(LoginTest.java:1)");
        assertThat(page.locator(".cls-name")).hasText("LoginTest");
        assertThat(page.locator(".cls-pkg")).hasText("com.acme");

        post("/api/v1/suites/" + suite + "/runs/1/finish", "{}");

        assertThat(page.locator(".status")).hasText("Finished", new LocatorAssertions.HasTextOptions().setTimeout(3000));
        assertThat(page.locator(".verdict")).hasText("1 test failed");
        assertThat(page).hasTitle("1 test failed - " + suite + " #1");
        assertThat(page.evaluate("window.notReloaded")).isEqualTo(true);
    }

    @Test
    void updatesKeepWhatTheReaderIsDoing() throws Exception {
        startRun("{\"framework\":\"JUNIT\"}");
        send("com.acme.A", "slow", 1, "RUNNING", null);
        send("com.acme.A", "broken", 1, "FAILED", "no");
        page.navigate(url("/suites/" + suite + "/runs/1"));
        test("broken").locator(".test-row").click(); // closes it
        page.locator("[data-filter=failed]").click();
        assertThat(test("slow")).isHidden();

        send("com.acme.A", "slow", 1, "PASSED", null);
        send("com.acme.A", "broken2", 1, "FAILED", "no");

        assertThat(test("broken2")).isVisible(within(3000));
        assertThat(test("slow")).isHidden();
        assertThat(test("broken")).not().hasClass(Pattern.compile("open"));
        assertThat(page.locator("[data-filter=passed] b")).hasText("1");
        assertThat(page.locator("[data-filter=failed] b")).hasText("2");
        assertThat(page.locator("#strip .cell")).hasCount(3);
        page.locator("[data-filter=all]").click();
        assertThat(page.locator(".test")).hasCount(3);
        assertThat(test("slow").locator(".st-icon .sr")).hasText("Passed");
    }

    @Test
    void simulatedRunShowsTheSameCountsAsReportJs() throws Exception {
        var simulator = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                "simulator/Simulator.java", "--url", url(""), "--suite", suite, "--pause", "100")
                .directory(Path.of("..").toFile()).inheritIO();
        simulator.environment().put("REPORT_API_KEY", ServerTest.API_KEY);
        var process = simulator.start();
        try {
            page.navigate(url("/"));
            var link = page.getByRole(AriaRole.LINK,
                    new Page.GetByRoleOptions().setName(suite).setExact(true));
            assertThat(link).isVisible(within(15_000));
            page.navigate(url("/suites/" + suite + "/runs/latest"));
            assertThat(page.locator(".status")).hasText("Finished",
                    new LocatorAssertions.HasTextOptions().setTimeout(20_000));
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
        } finally {
            process.destroy();
        }

        assertThat(page.locator(".filter:visible")).hasText(new String[] {"All 20", "Failed 4", "Skipped 4", "Passed 12"});
        assertThat(page.locator("#strip .cell")).hasCount(20);
        assertThat(page.locator(".tag", new Page.LocatorOptions().setHasText("Passed on retry"))).hasCount(1);

        // The screenshot is shown, and enlarges.
        var shot = test("payWithExpiredCard").locator(".shot");
        shot.scrollIntoViewIfNeeded();
        assertThat(shot.locator("img")).hasJSProperty("complete", true);
        assertThat((int) shot.locator("img").evaluate("img => img.naturalWidth")).isPositive();
        shot.click();
        assertThat(page.locator("#lightbox img")).isVisible();
    }

    @Test
    void textFromTestsIsNeverHtml() throws Exception {
        startRun("{\"framework\":\"JUNIT\",\"title\":\"<b>title</b>\"}");
        String attack = "<img src=x onerror=document.title='hacked'>";
        page.navigate(url("/suites/" + suite + "/runs/1"));
        send(attack, attack, 1, "FAILED", attack);

        assertThat(page.locator(".failure-msg")).hasText(attack);
        assertThat(page.locator(".cls-name")).hasText(attack);
        assertThat(page.locator("#results img, .report-title b")).hasCount(0);
    }

    @Test
    void stoppedProcessIsMentioned() throws Exception {
        startRun("{\"framework\":\"JUNIT\"}");
        mongo.getCollection("runs").updateOne(new Document("suiteName", suite), new Document("$set",
                new Document("lastActivityAt", Date.from(Instant.now().minusSeconds(301)))));

        page.navigate(url("/suites/" + suite + "/runs/1"));

        assertThat(page.locator("#summary .inactive")).containsText("No activity since");
        assertThat(page.locator(".status")).hasText("In progress");
    }

    @Test
    void runListFiltersByDayAndStatus() throws Exception {
        LocalDate day = LocalDate.of(2026, 10, 5);
        for (int i = 0; i < 3; i++) {
            startRun("{\"framework\":\"JUNIT\",\"startedAt\":\"" + day.plusDays(i) + "T12:00:00Z\"}");
        }
        post("/api/v1/suites/" + suite + "/runs/2/finish", "{}");

        page.navigate(url("/suites/" + suite));
        assertThat(page.locator("tbody th a")).hasText(new String[] {"#3", "#2", "#1"});
        page.getByLabel("From").fill("2026-10-05");
        page.getByLabel("To", new Page.GetByLabelOptions().setExact(true)).fill("2026-10-06");
        page.getByText("Show runs").click();
        assertThat(page.locator("tbody th a")).hasText(new String[] {"#2", "#1"});
        page.getByLabel("Status").selectOption("IN_PROGRESS");
        page.getByText("Show runs").click();
        assertThat(page.locator("tbody th a")).hasText(new String[] {"#1"});

        // New runs appear by themselves.
        startRun("{\"framework\":\"JUNIT\",\"startedAt\":\"2026-10-06T13:00:00Z\"}");
        assertThat(page.locator("tbody th a")).hasText(new String[] {"#4", "#1"},
                new LocatorAssertions.HasTextOptions().setTimeout(8000));
    }

    @Test
    void emptyRunSaysSoBeforeAndAfterItsEnd() throws Exception {
        startRun("{\"framework\":\"JUNIT\"}");
        page.navigate(url("/suites/" + suite + "/runs/1"));
        assertThat(page.locator(".verdict")).hasText("Waiting for the first result");
        assertThat(page.locator("#empty")).hasText("There are no results yet.");

        post("/api/v1/suites/" + suite + "/runs/1/finish", "{}");

        assertThat(page.locator(".status")).hasText("Finished", new LocatorAssertions.HasTextOptions().setTimeout(3000));
        assertThat(page.locator(".verdict")).hasText("No tests were run");
        assertThat(page.locator("#empty")).hasText("This run has no results.");
        page.reload();
        assertThat(page.locator("#empty")).hasText("This run has no results.");
        assertThat(page.locator(".filter:visible")).hasText(new String[] {"All 0", "Failed 0", "Skipped 0", "Passed 0"});
        assertThat(page.locator("#strip .cell")).hasCount(0);
    }

    @Test
    void runWithOnlySkippedTestsDoesNotLookPassed() throws Exception {
        startRun("{\"framework\":\"TESTNG\"}");
        send(result("a", "SKIPPED", new Document("skip", new Document("reason", "Not in staging"))));
        send(result("b", "SKIPPED", new Document()));
        // Successful configuration methods are not shown.
        send(result("setUp", "PASSED", new Document()).append("configMethod", true));
        post("/api/v1/suites/" + suite + "/runs/1/finish", "{}");

        page.navigate(url("/suites/" + suite + "/runs/1"));

        assertThat(page.locator(".verdict")).hasText("2 tests skipped, none run");
        assertThat(page.locator(".filter:visible")).hasText(new String[] {"All 2", "Failed 0", "Skipped 2", "Passed 0"});
        assertThat(page.locator("[data-filter=failed]")).isDisabled();
        assertThat(test("a").locator(".skip-reason")).hasText("Not in staging");
        assertThat(test("b").locator(".skip-reason")).hasText("No reason was reported by the test run.");
    }

    @Test
    void failedConfigurationMethodIsShownWithoutAnyTest() throws Exception {
        startRun("{\"framework\":\"TESTNG\"}");
        page.navigate(url("/suites/" + suite + "/runs/1"));

        send(result("setUp", "FAILED", failure("No database", "java.lang.IllegalStateException"))
                .append("configMethod", true));

        assertThat(test("setUp")).isVisible(within(3000));
        assertThat(page.locator(".verdict")).hasText("1 configuration method failed so far");
        assertThat(test("setUp").locator(".tag")).hasText("Configuration method");
        assertThat(test("setUp").locator(".failure-msg")).hasText("No database");
        post("/api/v1/suites/" + suite + "/runs/1/finish", "{}");
        assertThat(page.locator(".verdict")).hasText("1 configuration method failed",
                new LocatorAssertions.HasTextOptions().setTimeout(3000));
    }

    @Test
    void longLogsAndOtherFilesCanBeOpened() throws Exception {
        startRun("{\"framework\":\"JUNIT\"}");
        String log = "line of the log\n".repeat(10_000) + "the very last line";
        String trace = "java.lang.AssertionError" + "\n\tat com.acme.A.a(A.java:1)".repeat(50);
        sendWithFile(result("a", "FAILED", failure("no", trace).append("stdout", log)),
                "orders.zip", "application/zip", "ZIP CONTENT");
        sendWithFile(result("b", "FAILED", failure("no", "x")), "page.html", "text/html", "<script>alert(1)</script>");
        page.navigate(url("/suites/" + suite + "/runs/1"));

        var a = test("a");
        assertThat(a.locator(".trace pre")).hasClass(Pattern.compile("clamped"));
        a.getByText("Show the full trace").click();
        assertThat(a.locator(".trace pre")).not().hasClass(Pattern.compile("clamped"));

        a.getByText("Standard output").click();
        var output = a.locator("details", new Locator.LocatorOptions().setHasText("Standard output"));
        assertThat(output).containsText("This is only the beginning.");
        assertThat(output.locator("pre")).not().containsText("the very last line");
        var full = page.waitForPopup(() -> output.getByText("Open the full text").click());
        assertThat(full.locator("body")).containsText("the very last line");
        full.close();

        // Files that could run scripts are downloaded and never displayed.
        assertThat(a.locator(".shot")).hasCount(0);
        assertThat(download(a, "orders.zip")).isEqualTo("ZIP CONTENT");
        assertThat(download(test("b"), "page.html")).isEqualTo("<script>alert(1)</script>");
    }

    @Test
    void onlyTheFirstTwentyFailuresOpenByThemselves() throws Exception {
        startRun("{\"framework\":\"JUNIT\"}");
        for (int i = 1; i <= 18; i++) {
            send("com.acme.A", "t" + i, 1, "FAILED", "no");
        }
        page.navigate(url("/suites/" + suite + "/runs/1"));
        assertThat(page.locator(".test.open")).hasCount(18);

        for (int i = 19; i <= 25; i++) {
            send("com.acme.A", "t" + i, 1, "FAILED", "no");
        }

        assertThat(page.locator(".test")).hasCount(25, new LocatorAssertions.HasCountOptions().setTimeout(5000));
        assertThat(page.locator(".test.open")).hasCount(20);
        page.locator(".test:not(.open) .test-row").first().click();
        assertThat(page.locator(".test.open")).hasCount(21);

        page.reload();
        assertThat(page.locator(".test")).hasCount(25);
        assertThat(page.locator(".test.open")).hasCount(20);
    }

    @Test
    void wrongAddressesShowAPageWithAWayBack() throws Exception {
        startRun("{\"framework\":\"JUNIT\"}");
        String runs = "/suites/" + suite + "/runs/";
        var expected = new LinkedHashMap<String, Integer>();
        expected.put(runs + "2", 404);
        expected.put(runs + "0", 404);
        expected.put(runs + "-1", 404);
        expected.put(runs + "abc", 400);
        expected.put(runs + "99999999999999999999", 400);
        expected.put("/suites/unknown/runs/1", 404);
        expected.put("/suites/unknown/runs/latest", 404);
        expected.put("/suites/not%20valid", 400);
        expected.put("/suites/" + suite + "?page=-1", 400);
        expected.put("/suites/" + suite + "?from=yesterday", 400);
        expected.put("/nothing/here", 404);

        for (var address : expected.entrySet()) {
            var response = page.navigate(url(address.getKey()));
            assertThat(response.status()).as(address.getKey()).isEqualTo(address.getValue());
            assertThat(page.locator("h1").allInnerTexts()).as(address.getKey())
                    .containsExactly("This page is not available");
            assertThat(page.getByText("All suites")).hasAttribute("href", "/");
        }
        // The browser also logs the status of each page.
        assertThat(browserErrors).allMatch(e -> e.startsWith("Failed to load resource"));
        browserErrors.clear();
    }

    @Test
    void unknownApiAddressStaysJson() throws Exception {
        for (String accept : List.of("*/*", "application/json")) {
            var response = http.send(HttpRequest.newBuilder(URI.create(url("/api/v1/nothing")))
                    .header("Accept", accept).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(404);
            assertThat(JsonPath.<Integer>read(response.body(), "$.status")).isEqualTo(404);
        }
    }

    @Test
    void wrongResultAddressIsNotAServerError() throws Exception {
        startRun("{\"framework\":\"JUNIT\"}");
        for (String id : List.of("abc", "0123456789abcdef01234567")) {
            var response = http.send(HttpRequest.newBuilder(URI.create(
                    url("/suites/" + suite + "/runs/1/results/" + id + "/details"))).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(id).isEqualTo(404);
        }
    }

    // --- helpers

    private Locator test(String name) {
        return page.locator(".test").filter(new Locator.FilterOptions().setHas(
                page.locator(".test-name").getByText(name, new Locator.GetByTextOptions().setExact(true))));
    }

    private static LocatorAssertions.IsVisibleOptions within(int millis) {
        return new LocatorAssertions.IsVisibleOptions().setTimeout(millis);
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private void startRun(String json) throws Exception {
        post("/api/v1/suites/" + suite + "/runs", json);
    }

    private void send(String className, String method, int attempt, String status, String message) throws Exception {
        var failure = message == null ? null : new Document("kind", "ASSERTION").append("type", "java.lang.AssertionError")
                .append("message", message)
                .append("stackTrace", "java.lang.AssertionError\n\tat org.junit.Assert.fail(Assert.java:1)\n\tat "
                        + className + "." + method + "(LoginTest.java:1)");
        post("/api/v1/suites/" + suite + "/runs/1/results", new Document("testKey", className + "#" + method)
                .append("className", className).append("methodName", method)
                .append("attempt", new Document("number", attempt).append("status", status).append("failure", failure))
                .toJson());
    }

    private static Document result(String method, String status, Document attempt) {
        return new Document("testKey", "com.acme.A#" + method).append("className", "com.acme.A")
                .append("methodName", method)
                .append("attempt", with(new Document("number", 1).append("status", status), attempt));
    }

    private static Document with(Document target, Document more) {
        target.putAll(more);
        return target;
    }

    private static Document failure(String message, String stackTrace) {
        return new Document("failure", new Document("kind", "ERROR").append("message", message)
                .append("stackTrace", stackTrace));
    }

    private void send(Document result) throws Exception {
        post("/api/v1/suites/" + suite + "/runs/1/results", result.toJson());
    }

    private void sendWithFile(Document result, String name, String type, String content) throws Exception {
        String body = "--cut\r\nContent-Disposition: form-data; name=\"result\"\r\nContent-Type: application/json\r\n\r\n"
                + result.toJson() + "\r\n--cut\r\nContent-Disposition: form-data; name=\"files\"; filename=\"" + name
                + "\"\r\nContent-Type: " + type + "\r\n\r\n" + content + "\r\n--cut--\r\n";
        post("/api/v1/suites/" + suite + "/runs/1/results", "multipart/form-data; boundary=cut", body);
    }

    private String download(Locator test, String name) throws Exception {
        var download = page.waitForDownload(() -> test.getByText(name).click());
        assertThat(download.suggestedFilename()).isEqualTo(name);
        return Files.readString(download.path());
    }

    private void post(String path, String json) throws Exception {
        post(path, "application/json", json);
    }

    private void post(String path, String type, String body) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", type).header("X-Api-Key", ServerTest.API_KEY)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isBetween(200, 299);
    }
}
