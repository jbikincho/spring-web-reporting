package io.github.reporting.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** JUnit projects. */
class JUnitProjectsIT extends RealProjects {

    JUnitProjectsIT() {
        super("report-junit");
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
    void importedFilesGiveTheSameCounts() throws Exception {
        maven("junit", reporting(), "-Dsurefire.rerunFailingTestsCount=2");

        String run = imported(work, "surefire-reports");
        assertThat(run).contains("\"finished\":true", "\"warnings\":[]");
        assertThat(totals(run)).isEqualTo(totals(read("/runs/1")));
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
    void gradleProjectReportsTheSame() throws Exception {
        assertThat(gradle("junit", "junit")).contains("[test-report] Report:");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 16, "passed", 6, "failed", 4, "errors", 2, "skipped", 6, "configFailed", 1));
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

        assertTotals(read("/runs/1"), Map.of("total", 12, "passed", 2, "failed", 10));
        assertThat(screenshots(name -> name.replaceAll("\\(.*\\[", " [").replaceAll("].*|\\(.*", ""))).containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                Map.entry("productIsAvailable", 1), Map.entry("headingIsShown", 0), Map.entry("paymentIsAccepted", 1), Map.entry("cartIsEmpty", 1),
                // @BeforeEach fails
                Map.entry("afterLogin", 1), Map.entry("payAfterLogin [1", 1), Map.entry("payAfterLogin [2", 1),
                // @AfterEach fails. When the test failed before, its own screenshot is enough.
                Map.entry("onlyCleanupFails", 1), Map.entry("testAndCleanupFail", 1),
                Map.entry("heading [1", 0), Map.entry("heading [2", 1), Map.entry("twoBrowsers", 2)));
    }
}
