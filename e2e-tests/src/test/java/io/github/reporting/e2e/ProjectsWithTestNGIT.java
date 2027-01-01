package io.github.reporting.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** TestNG projects. The JUnit listener is there too, because Surefire 3.6 and newer runs TestNG through JUnit. */
class ProjectsWithTestNGIT extends RealProjects {

    private static final Map<String, Integer> TOTALS = Map.of("total", 20, "running", 0, "passed", 12, "flaky", 2,
            "configFailed", 1);

    ProjectsWithTestNGIT() {
        super("report-junit", "report-testng");
    }

    @ParameterizedTest(name = "TestNG {0}, Surefire {1}")
    @CsvSource({"7.13.0, 3.7.0", "7.5.1, 3.7.0", "7.13.0, 3.5.4", "7.5.1, 3.2.5", "7.6.1, 2.22.2"})
    void everyTestIsReportedOnce(String testng, String surefire) throws Exception {
        maven("testng", reporting(), "-Dtestng.version=" + testng, "-Dsurefire.version=" + surefire);

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true", "\"outcome\":\"FAILED\"", "\"framework\":\"TESTNG\"");
        // TestNG 7.6 calls a test failed when its data provider fails. Older and newer versions call it skipped.
        assertTotals(run, TOTALS);
        assertTotals(run, testng.startsWith("7.6.") ? Map.of("failed", 4, "errors", 2, "skipped", 4)
                : Map.of("failed", 3, "errors", 1, "skipped", 5));
        assertThat(JsonPath.<Integer>read(read("/runs"), "$.totalItems")).isEqualTo(1);
    }

    /** Newer versions of Surefire do not write testng-results.xml. */
    @ParameterizedTest(name = "TestNG {0}, Surefire {1}")
    @CsvSource({"7.13.0, 3.5.4", "7.5.1, 3.2.5", "7.6.1, 2.22.2"})
    void importedFilesGiveTheSameCounts(String testng, String surefire) throws Exception {
        maven("testng", reporting(), "-Dtestng.version=" + testng, "-Dsurefire.version=" + surefire);

        String run = imported(work, "surefire-reports");
        assertThat(run).contains("\"framework\":\"TESTNG\"", "\"warnings\":[]");
        assertThat(totals(run)).isEqualTo(totals(read("/runs/1")));
        String tests = "$[?(@.configMethod == false)].";
        String imported = get("/api/v1/suites/" + suite + "-import/runs/1/results").body();
        for (String field : List.of("testKey", "displayName", "signature", "status")) {
            assertThat(JsonPath.<List<String>>read(imported, tests + field)).as(field)
                    .containsExactlyInAnyOrderElementsOf(JsonPath.read(read("/runs/1/results"), tests + field));
        }
    }

    @Test
    void allFieldsAreStored() throws Exception {
        maven("testng", reporting());
        String results = read("/runs/1/results");

        String added = result(results, "addsItem");
        assertThat(JsonPath.<String>read(added, "$.className")).isEqualTo("shop.CartTest");
        assertThat(JsonPath.<String>read(added, "$.container")).contains(" / ");
        assertThat(JsonPath.<String>read(added, "$.description")).isEqualTo("One item can be added");
        assertThat(JsonPath.<List<String>>read(added, "$.tags")).containsExactly("cart", "smoke");
        assertThat(JsonPath.<String>read(added, "$.signature")).isEqualTo("addsItem()");
        assertThat(JsonPath.<String>read(added, "$.attempts[0].stdout.text")).isEqualTo("Adding an item\nAdded");
        assertThat(JsonPath.<String>read(added, "$.attempts[0].sourceStatus")).isEqualTo("PASS");
        assertThat(JsonPath.<List<String>>read(added, "$.extra[?(@.name == 'owner')].value"))
                .containsExactly("team-a, team-b");

        String failed = result(results, "totalIsWrong");
        assertThat(JsonPath.<String>read(failed, "$.attempts[0].failure.kind")).isEqualTo("ASSERTION");
        assertThat(JsonPath.<String>read(failed, "$.attempts[0].failure.message.text")).startsWith("Cart total expected");
        assertThat(JsonPath.<String>read(failed, "$.attempts[0].failure.stackTrace.text")).contains("CartTest.java:");
        assertThat(JsonPath.<Integer>read(failed, "$.attempts[0].attachments[0].size")).isEqualTo(3);
        assertThat(JsonPath.<List<String>>read(failed, "$.extra[*].name")).containsExactly("browser");

        assertThat(names(results, "pay")).containsExactlyInAnyOrder("pay [card, 1]", "pay [null, 2]", "pay [card, 1] #2");
        String nullParameter = details(results, "pay [null, 2]");
        assertThat(JsonPath.<List<String>>read(nullParameter, "$.parameters")).containsExactly(null, "2");
        assertThat(JsonPath.<String>read(nullParameter, "$.dataProvider")).isEqualTo("payments");
        assertThat(JsonPath.<String>read(nullParameter, "$.signature")).isEqualTo("pay(java.lang.String, int)");

        assertThat(names(results, "mostlyWorks")).containsExactlyInAnyOrder("mostlyWorks #1", "mostlyWorks #2",
                "mostlyWorks #3");
        String tolerated = details(results, "mostlyWorks #2");
        assertThat(JsonPath.<String>read(tolerated, "$.status")).isEqualTo("PASSED");
        assertThat(JsonPath.<String>read(tolerated, "$.attempts[0].sourceStatus")).isEqualTo("SUCCESS_PERCENTAGE_FAILURE");
        assertThat(JsonPath.<Object>read(tolerated, "$.attempts[0].failure")).isNotNull();

        assertThat(names(results, "opens")).containsExactlyInAnyOrder("opens (Chrome)", "opens (Firefox)");

        assertThat(JsonPath.<String>read(result(results, "onlyInStaging"), "$.attempts[0].skip.reason"))
                .isEqualTo("Not in staging");
        String dependent = result(results, "afterTotal");
        assertThat(JsonPath.<String>read(dependent, "$.attempts[0].skip.reason")).contains("totalIsWrong");
        assertThat(JsonPath.<List<String>>read(dependent, "$.dependsOnMethods")).first().asString().endsWith("totalIsWrong");
        assertThat(JsonPath.<String>read(result(results, "neverGenerated"), "$.attempts[0].skip.details.text"))
                .contains("No test data");
        assertThat(JsonPath.<String>read(result(results, "tooSlow"), "$.attempts[0].failure.type"))
                .endsWith("ThreadTimeoutException");

        String setup = result(results, "connect");
        assertThat(JsonPath.<Boolean>read(setup, "$.configMethod")).isTrue();
        assertThat(JsonPath.<String>read(setup, "$.attempts[0].failure.message.text")).isEqualTo("No database");
        assertThat(JsonPath.<String>read(result(results, "first"), "$.attempts[0].skip.reason"))
                .isEqualTo("Not run because connect failed: No database");
        assertThat(names(results, "openCart")).contains("openCart for addsItem", "openCart for flaky #2");
    }

    @Test
    void retriesAreAttemptsOfTheSameTest() throws Exception {
        maven("testng", reporting());

        String results = read("/runs/1/results");
        assertThat(attempts(result(results, "flaky"))).containsExactly("FAILED", "PASSED");
        assertThat(attempts(result(results, "alwaysFails"))).containsExactly("FAILED", "FAILED");
        // The retry gets a new User object from the data provider.
        assertThat(names(results, "logIn")).containsExactlyInAnyOrder("logIn [shop.CartTest$User]",
                "logIn [shop.CartTest$User] #2");
        assertThat(attempts(details(results, "logIn [shop.CartTest$User]"))).containsExactly("FAILED", "PASSED");
        assertThat(attempts(details(results, "logIn [shop.CartTest$User] #2"))).containsExactly("PASSED");
    }

    @Test
    void parallelTestsAreNotMixedUp() throws Exception {
        maven("testng", reporting(), "-Dsurefire.version=3.5.4", "-Dparallel=methods", "-DthreadCount=8");

        assertTotals(read("/runs/1"), TOTALS);
        String results = read("/runs/1/results");
        assertThat(attempts(result(results, "flaky"))).containsExactly("FAILED", "PASSED");
        assertThat(attempts(result(results, "alwaysFails"))).containsExactly("FAILED", "FAILED");
    }

    /** Only Surefire 3.6 and newer repeats failed TestNG tests. It starts TestNG again for that. */
    @Test
    void rerunsBySurefireAreAttemptsToo() throws Exception {
        maven("testng", reporting(), "-Dsurefire.rerunFailingTestsCount=1");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, TOTALS);
        String results = read("/runs/1/results");
        assertThat(attempts(result(results, "totalIsWrong"))).containsExactly("FAILED", "FAILED");
        assertThat(attempts(result(results, "alwaysFails"))).containsExactly("FAILED", "FAILED", "FAILED", "FAILED");
        assertThat(attempts(result(results, "connect"))).containsExactly("FAILED", "FAILED");
        assertThat(attempts(result(results, "addsItem"))).containsExactly("PASSED");
    }

    /** Surefire 3.6 and newer does not support suite files. */
    @Test
    void sameTestInTwoPartsOfASuiteFile() throws Exception {
        maven("testng", reporting(), "-Dsurefire.suiteXmlFiles=src/test/resources/browsers.xml",
                "-Dsurefire.version=3.5.4");

        assertTotals(read("/runs/1"), Map.of("total", 2, "passed", 2));
        assertThat(read("/runs/1")).contains("\"finished\":true", "\"expectedTests\":2");
        String results = read("/runs/1/results");
        assertThat(names(results, "addsItem")).containsExactlyInAnyOrder("addsItem - Chrome", "addsItem - Firefox");
        assertThat(JsonPath.<String>read(details(results, "addsItem - Chrome"), "$.container"))
                .isEqualTo("Nightly / Chrome");
    }

    /** Two files, and one file that includes the two. */
    @ParameterizedTest
    @ValueSource(strings = {"src/test/resources/first.xml,src/test/resources/second.xml", "src/test/resources/both.xml"})
    void severalSuitesAreOneRunWithoutAWrongNumberOfExpectedTests(String files) throws Exception {
        maven("testng", reporting(), "-Dsurefire.suiteXmlFiles=" + files, "-Dsurefire.version=3.5.4");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 3, "passed", 3));
        assertThat(JsonPath.<Integer>read(read("/runs"), "$.totalItems")).isEqualTo(1);
        // Each suite is known only when it starts, so the total is not known at the beginning.
        assertThat(JsonPath.<Integer>read(run, "$.expectedTests")).isNull();
        assertThat(names(read("/runs/1/results"), "addsItem")).hasSize(1);
    }

    @Test
    void gradleProjectReportsTheSame() throws Exception {
        assertThat(gradle("testng", "testng")).contains("[test-report] Report:");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true");
        assertTotals(run, TOTALS);
        assertThat(attempts(result(read("/runs/1/results"), "flaky"))).containsExactly("FAILED", "PASSED");
    }

    /** Each framework has its own run, and no test is in both. */
    @Test
    void projectWithJUnitAndTestNG() throws Exception {
        maven("mixed", reporting());

        String runs = read("/runs");
        assertThat(JsonPath.<Integer>read(runs, "$.totalItems")).isEqualTo(2);
        for (String framework : List.of("JUNIT", "TESTNG")) {
            String run = "$.items[?(@.framework == '" + framework + "')]";
            assertThat(JsonPath.<List<Boolean>>read(runs, run + ".finished")).containsExactly(true);
            assertThat(JsonPath.<List<Integer>>read(runs, run + ".totals.total"))
                    .containsExactly(framework.equals("JUNIT") ? 1 : 2);
            assertThat(JsonPath.<List<Integer>>read(runs, run + ".totals.failed"))
                    .containsExactly(framework.equals("JUNIT") ? 0 : 1);
        }
    }

    @Test
    void failuresBeforeACrashAreSaved() throws Exception {
        maven("testng", reporting(), "-Dtest=Crash");

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":false");
        assertTotals(run, Map.of("failed", 1));
    }

    @Test
    void testsRunNormallyWithoutTheServer() throws Exception {
        String withoutReporting = maven("testng", List.of());
        String withoutServer = maven("testng", List.of("-Dreport.url=http://localhost:" + freePort(), "-Dreport.suite=x"));

        assertThat(summary(withoutServer)).isEqualTo(summary(withoutReporting));
        assertThat(withoutReporting).doesNotContain("[test-report]");
        assertThat(withoutServer).contains("[test-report] WARNING");
    }

    @Test
    void failuresInTheBrowserHaveScreenshots() throws Exception {
        maven("testng-playwright", reporting());

        assertTotals(read("/runs/1"), Map.of("total", 4, "passed", 1, "failed", 2, "skipped", 1, "configFailed", 1));
        assertThat(screenshots(name -> name)).containsAllEntriesOf(Map.of("paymentIsAccepted", 1, "headingIsShown", 0,
                "productIsAvailable", 1,
                "logIn for afterLogin", 1, "afterLogin", 0));
    }

    private static List<String> names(String results, String method) {
        return JsonPath.read(results, "$[?(@.methodName == '" + method + "')].displayName");
    }
}
