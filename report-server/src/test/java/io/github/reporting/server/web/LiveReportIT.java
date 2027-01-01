package io.github.reporting.server.web;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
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

    private void post(String path, String json) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json").header("X-Api-Key", ServerTest.API_KEY)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isBetween(200, 299);
    }
}
