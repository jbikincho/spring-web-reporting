package io.github.reporting.server.importer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.xml.stream.XMLStreamException;

import io.github.reporting.server.run.FailureKind;
import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.NewResult;
import io.github.reporting.server.run.TestStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

/** Every field of the three formats, mostly with files that the frameworks wrote for the projects in e2e-tests. */
class ParserTest {

    private static final Times WARSAW = new Times(ZoneId.of("Europe/Warsaw"));

    // --- JUnit XML

    @Test
    void surefireWithReruns() throws Exception {
        var report = junit("surefire/TEST-shop.CartTest.xml");

        assertThat(statuses(report)).isEqualTo(Map.of(TestStatus.PASSED, 7L, TestStatus.FAILED, 3L, TestStatus.SKIPPED, 2L));
        assertThat(attempts(test(report, "flaky"))).containsExactly(TestStatus.FAILED, TestStatus.PASSED);
        assertThat(attempts(test(report, "breaks")))
                .containsExactly(TestStatus.FAILED, TestStatus.FAILED, TestStatus.FAILED);
        var second = test(report, "breaks").attempts().get(1).result();
        assertThat(second.sourceStatus()).isEqualTo("rerunError");
        assertThat(second.failure().stackTrace()).startsWith("java.lang.IllegalStateException: No connection");
        assertThat(report.containers().getFirst().name()).isEqualTo("shop.CartTest");
        assertThat(report.containers().getFirst().properties()).extracting(NameValue::name).contains("java.version");
    }

    @Test
    void surefireFields() throws Exception {
        var report = junit("surefire-cart-without-reruns.xml");

        var failed = test(report, "totalIsWrong").attempts().getFirst().result();
        assertThat(failed.sourceStatus()).isEqualTo("failure");
        assertThat(failed.durationMs()).isPositive();
        assertThat(failed.failure().kind()).isEqualTo(FailureKind.ASSERTION);
        assertThat(failed.failure().type()).isEqualTo("org.opentest4j.AssertionFailedError");
        assertThat(failed.failure().message()).isEqualTo("Cart total ==> expected: <118> but was: <157>");
        assertThat(failed.failure().stackTrace()).contains("at shop.CartTest.totalIsWrong(CartTest.java:");
        assertThat(test(report, "breaks").attempts().getFirst().result().failure().kind()).isEqualTo(FailureKind.ERROR);

        var passed = test(report, "addsItem").attempts().getFirst().result();
        assertThat(passed.stdout()).isEqualTo("Adding an item\n");
        assertThat(passed.stderr()).isEqualTo("A warning\n");

        assertThat(skip(report, "later").reason()).isEqualTo("Waiting for the new API");
        assertThat(skip(report, "onlyInStaging").reason()).isEqualTo("Assumption failed: Not in staging");
        assertThat(skip(report, "onlyInStaging").details()).contains("at shop.CartTest.onlyInStaging");
        assertThat(report.tests()).extracting(t -> t.description().displayName())
                .contains("quantity(int)[1]", "quantity(int)[2]");
        assertThat(test(report, "hint").description().className()).isEqualTo("shop.CartTest$WhenEmpty");
    }

    @Test
    void failedClassIsNotCountedAsTest() throws Exception {
        for (String file : List.of("surefire", "gradle")) {
            var test = junit(file + "/TEST-shop.BrokenSetupTest.xml").tests().getFirst().description();
            assertThat(test.configMethod()).isTrue();
            assertThat(test.displayName()).isEqualTo("BrokenSetupTest (setup or cleanup)");
        }
        // Surefire 2.22 uses the name of the class. Some tools use the same name for a skipped class.
        assertThat(junitText("<testsuite><testcase classname='a.B' name='a.B'><error/></testcase></testsuite>")
                .tests().getFirst().description().configMethod()).isTrue();
        assertThat(junitText("<testsuite><testcase classname='a.B' name='a.B'><skipped/></testcase></testsuite>")
                .tests().getFirst().description().configMethod()).isFalse();
    }

    @Test
    void gradleWritesEveryExceptionAsFailure() throws Exception {
        var report = junit("gradle/TEST-shop.CartTest.xml");

        var failure = test(report, "breaks").attempts().getFirst().result().failure();
        assertThat(failure.kind()).isEqualTo(FailureKind.ERROR);
        assertThat(failure.message()).isEqualTo("No connection");
        assertThat(test(report, "totalIsWrong").attempts().getFirst().result().failure().kind())
                .isEqualTo(FailureKind.ASSERTION);
        assertThat(skip(report, "onlyInStaging").reason()).isEqualTo("Assumption failed: Not in staging");
        assertThat(report.hostname()).isEqualTo("ci-runner-07");
        var container = report.containers().getFirst();
        assertThat(container.startedAt()).isEqualTo("2027-01-01T19:13:31.466Z");
        assertThat(container.durationMs()).isEqualTo(38);
        // Gradle collects the output of the whole class.
        assertThat(container.stdout()).isEqualTo("Adding an item\n");
        assertThat(container.stderr()).isEqualTo("A warning\n");
    }

    @Test
    void mentionedFiles() throws Exception {
        assertThat(test(junit("northwind/TEST-com.northwind.ui.LoginTest.xml"), "loginWithValidCredentials").attempts()
                .getFirst().mentioned()).containsExactly("target/screenshots/LoginTest.loginWithValidCredentials.png");
        var checkout = junit("northwind/TEST-com.northwind.ui.CheckoutTest.xml");
        assertThat(test(checkout, "payWithExpiredCard").attempts().getFirst().mentioned()).containsExactly(
                "/builds/northwind/shop-ui/target/screenshots/CheckoutTest_payWithExpiredCard_2026-10-07T21-04-12.png");
        assertThat(test(checkout, "retryShipmentQuote").attempts()).extracting(Report.Attempt::mentioned).containsExactly(
                List.of("target/screenshots/CheckoutTest_retryShipmentQuote-attempt1.png"), List.of());
        assertThat(test(junit("northwind/TEST-com.northwind.ui.SearchTest.xml"), "filterByPriceRange").attempts()
                .getFirst().mentioned()).containsExactly("target/screenshots/SearchTest/filterByPriceRange.png");
    }

    @Test
    void rareJUnitFields() throws Exception {
        var report = junitText("""
                <testsuites><testsuite name="all"><testsuite name="a.B" package="a" time="1,234.5">
                  <testcase classname="a.B" name="x" group="smoke, slow" assertions="3" timestamp="2026-10-07T21:02:58" time="2">
                    <properties><property name="owner">team-a</property></properties>
                  </testcase>
                  <testcase classname="a.B" name="x"/>
                </testsuite></testsuite></testsuites>""");

        assertThat(report.containers()).hasSize(1);
        assertThat(report.containers().getFirst().durationMs()).isEqualTo(1_234_500);
        assertThat(report.containers().getFirst().extra()).containsExactly(new NameValue("package", "a"));
        var test = report.tests().getFirst();
        assertThat(test.description().tags()).containsExactly("smoke", "slow");
        assertThat(test.description().extra())
                .containsExactly(new NameValue("owner", "team-a"), new NameValue("assertions", "3"));
        assertThat(test.attempts().getFirst().result().startedAt()).isEqualTo("2026-10-07T19:02:58Z");
        assertThat(test.attempts().getFirst().result().finishedAt()).isEqualTo("2026-10-07T19:03:00Z");
        assertThat(report.tests()).extracting(t -> t.description().testKey()).containsExactly("a.B#x", "a.B#x#2");
    }

    @Test
    void onlyTheLastHundredAttemptsAreKept() throws Exception {
        String reruns = "<rerunFailure message='again'/>".repeat(150);
        var attempts = junitText("<testsuite><testcase classname='a.B' name='x'><failure message='first'/>" + reruns
                + "</testcase></testsuite>").tests().getFirst().attempts();

        assertThat(attempts).extracting(a -> a.result().number())
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 100).boxed().toList());
    }

    // --- TestNG

    @Test
    void testNgResults() throws Exception {
        var report = testNg("testng-results.xml");

        assertThat(report.tests().stream().filter(t -> !t.description().configMethod())
                .collect(Collectors.groupingBy(ParserTest::statusOf, Collectors.counting())))
                .isEqualTo(Map.of(TestStatus.PASSED, 12L, TestStatus.FAILED, 3L, TestStatus.SKIPPED, 5L));
        assertThat(attempts(test(report, "flaky"))).containsExactly(TestStatus.FAILED, TestStatus.PASSED);
        assertThat(attempts(test(report, "alwaysFails"))).containsExactly(TestStatus.FAILED, TestStatus.FAILED);
        assertThat(report.tests().stream().filter(t -> "logIn".equals(t.description().methodName()))
                .map(ParserTest::attempts)).containsExactlyInAnyOrder(
                        List.of(TestStatus.FAILED, TestStatus.PASSED), List.of(TestStatus.PASSED));

        var adds = test(report, "addsItem");
        assertThat(adds.description().signature()).isEqualTo("addsItem()");
        assertThat(adds.description().description()).isEqualTo("One item can be added");
        assertThat(adds.description().tags()).containsExactly("cart", "smoke");
        assertThat(adds.description().extra()).containsExactly(new NameValue("owner", "team-a, team-b"));
        assertThat(adds.description().container()).isEqualTo("Surefire suite / Surefire test");
        assertThat(adds.attempts().getFirst().result().stdout()).isEqualTo("Adding an item\nAdded");
        assertThat(adds.attempts().getFirst().result().sourceStatus()).isEqualTo("PASS");
        assertThat(adds.attempts().getFirst().result().startedAt()).isEqualTo("2027-01-01T19:13:27Z");

        assertThat(report.tests().stream().map(Report.Test::description).filter(d -> "pay".equals(d.methodName())))
                .extracting(NewResult::testKey).containsExactlyInAnyOrder(
                        "shop.CartTest#pay(java.lang.String, int) [card, 1]",
                        "shop.CartTest#pay(java.lang.String, int) [card, 1]#2",
                        "shop.CartTest#pay(java.lang.String, int) [null, 2]");
        assertThat(report.tests().stream().map(Report.Test::description).filter(d -> "pay".equals(d.methodName())))
                .allMatch(d -> d.dataProvider().equals("payments"))
                .anySatisfy(d -> assertThat(d.parameters()).containsExactly(null, "2"));
        assertThat(report.tests()).extracting(t -> t.description().displayName())
                .contains("opens (Chrome)", "opens (Firefox)");

        assertThat(test(report, "afterTotal").description().dependsOnMethods())
                .containsExactly("shop.CartTest.totalIsWrong");
        assertThat(skip(report, "onlyInStaging").reason()).isEqualTo("Not in staging");
        var connect = test(report, "connect");
        assertThat(connect.description().configMethod()).isTrue();
        assertThat(connect.attempts().getFirst().result().failure().message()).isEqualTo("No database");
        assertThat(connect.attempts().getFirst().result().failure().kind()).isEqualTo(FailureKind.ERROR);
        assertThat(test(report, "totalIsWrong").attempts().getFirst().result().failure().kind())
                .isEqualTo(FailureKind.ASSERTION);
    }

    @Test
    void testNgNamesAndGroupDependencies() throws Exception {
        var report = testNg("testng-named.xml");

        var buys = test(report, "buys");
        assertThat(buys.description().displayName()).isEqualTo("buys (Chrome 129)");
        assertThat(buys.description().dependsOnGroups()).containsExactly("login");
        assertThat(buys.attempts().getFirst().mentioned()).containsExactly("/builds/shop/target/log.txt");
    }

    @Test
    void severalTestNgSuites() throws Exception {
        var report = testNg("testng-suites.xml");

        assertThat(report.containers()).extracting(c -> c.name()).containsExactly("Second / Browsers", "First / Adding");
        assertThat(test(report, "addsItem").description().testKey()).isEqualTo("[First / Adding] shop.CartTest#addsItem()");
        assertThat(test(report, "addsItem").description().extra())
                .contains(new NameValue("Suite and test", "First / Adding"));
    }

    /** TestNG writes these only when it is configured to. */
    @Test
    void optionalTestNgFields() throws Exception {
        var report = new TestNgXmlParser(WARSAW, new Report.Keys()).parse(xml("""
                <testng-results><suite name="S"><test name="T"><class name="a.B">
                  <test-method name="x" signature="x()[pri:0, instance:a.B@1]" status="FAIL" groups="one, two" new-field="1">
                    <exception class="a.MyException"><message>No</message><short-stacktrace>short</short-stacktrace></exception>
                    <attributes><attribute name="screenshot">a.png</attribute><attribute name="browser">Chrome</attribute></attributes>
                  </test-method>
                </class></test></suite></testng-results>"""));

        var test = report.tests().getFirst();
        assertThat(test.description().tags()).containsExactly("one", "two");
        assertThat(test.description().extra()).contains(new NameValue("browser", "Chrome"), new NameValue("new-field", "1"));
        assertThat(test.attempts().getFirst().mentioned()).containsExactly("a.png");
        assertThat(test.attempts().getFirst().result().failure().stackTrace()).isEqualTo("short");
    }

    // --- Playwright

    @Test
    void playwrightResults() throws Exception {
        var report = new PlaywrightJsonParser(WARSAW, new Report.Keys())
                .parse(JsonMapper.shared().readTree(read("playwright.json")));

        assertThat(statuses(report)).isEqualTo(Map.of(TestStatus.PASSED, 6L, TestStatus.FAILED, 3L, TestStatus.SKIPPED, 4L));
        var adds = named(report, "Cart › adds an item - webkit");
        assertThat(adds.description().testKey()).isEqualTo("[webkit] cart.spec.ts › Cart › adds an item");
        assertThat(adds.description().container()).isEqualTo("webkit / cart.spec.ts");
        assertThat(adds.description().className()).isEqualTo("cart.spec.ts");
        assertThat(adds.description().tags()).containsExactly("@smoke");
        assertThat(adds.description().extra()).contains(new NameValue("issue", "SHOP-1"),
                new NameValue("Location", "cart.spec.ts:5"), new NameValue("Worker", "1"))
                .anyMatch(e -> e.name().equals("Steps") && e.value().startsWith("open the shop ("));
        assertThat(adds.attempts().getFirst().result().stdout()).isEqualTo("Adding an item\n");
        assertThat(adds.attempts().getFirst().result().stderr()).isEqualTo("A warning\n");
        assertThat(adds.attempts().getFirst().result().startedAt()).isEqualTo("2027-01-01T19:13:32.232Z");
        assertThat(adds.attempts().getFirst().result().durationMs()).isEqualTo(388);

        assertThat(attempts(named(report, "Cart › works on the second try - chromium")))
                .containsExactly(TestStatus.FAILED, TestStatus.PASSED);
        var total = named(report, "Cart › shows the total - chromium").attempts().getLast();
        assertThat(total.mentioned()).anyMatch(f -> f.endsWith("/test-failed-1.png"));
        assertThat(total.result().failure().kind()).isEqualTo(FailureKind.ASSERTION);
        assertThat(total.result().failure().message()).contains("157", "118").doesNotContain("\u001b");
        assertThat(total.result().failure().stackTrace()).contains("cart.spec.ts:19:38", "> 19 |");

        var known = named(report, "Cart › accepts vouchers - chromium");
        assertThat(statusOf(known)).isEqualTo(TestStatus.PASSED);
        assertThat(known.description().extra()).contains(new NameValue("Expected status", "failed"));
        assertThat(named(report, "Cart › ships abroad - chromium").attempts().getFirst().result().skip().reason())
                .isEqualTo("Not in staging");
        assertThat(named(report, "Orders › can be deleted - api").attempts().getFirst().result().skip().reason())
                .isEqualTo("Did not run, because a test or hook before it failed");
        assertThat(report.containers().getFirst().properties())
                .contains(new NameValue("Playwright version", "1.66.1"), new NameValue("actualWorkers", "2"));
        assertThat(report.containers().getFirst().startedAt()).isEqualTo("2027-01-01T19:13:32.076Z");
    }

    @Test
    void playwrightErrorsOutsideOfTestsAndIncludedFiles() throws Exception {
        var report = new PlaywrightJsonParser(WARSAW, new Report.Keys()).parse(JsonMapper.shared().readTree("""
                {"config":{}, "errors":[{"message":"Error: No environment"}], "suites":[{"title":"a.ts","specs":[
                  {"title":"x","file":"a.ts","line":1,"tests":[
                    {"expectedStatus":"passed","projectName":"","results":[{"status":"passed","retry":0,
                     "attachments":[{"name":"note","contentType":"text/plain","body":"aGk="}]}]},
                    {"expectedStatus":"passed","projectName":"","results":[]}]}]}]}"""));

        assertThat(report.tests()).extracting(t -> t.description().testKey())
                .containsExactly("a.ts › x", "a.ts › x #2", "Errors outside of tests #1");
        assertThat(report.tests().get(0).attempts().getFirst().included().getFirst().open().readAllBytes())
                .asString(StandardCharsets.UTF_8).isEqualTo("hi");
        assertThat(report.tests().get(1).attempts().getFirst().result().skip().reason())
                .isEqualTo("The run ended before this test started");
        assertThat(report.tests().get(2).description().configMethod()).isTrue();
    }

    // --- common rules

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
            "2026-10-07T21:02:58, 2026-10-07T19:02:58Z",
            "2026-10-07T21:02:58.25, 2026-10-07T19:02:58.250Z",
            "2026-10-07T21:02:58Z, 2026-10-07T21:02:58Z",
            "2026-10-07T21:02:58+01:00, 2026-10-07T20:02:58Z",
            "2026-10-07T21:02:58 CEST, 2026-10-07T19:02:58Z",
            "2026-10-07T21:02:58 UTC, 2026-10-07T21:02:58Z",
            "yesterday, null"})
    void times(String text, Instant expected) {
        assertThat(WARSAW.instant(text)).isEqualTo(expected);
    }

    @Test
    void xmlCannotReadFilesOfTheServer() {
        String text;
        try {
            text = xml("""
                    <!DOCTYPE testsuite [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
                    <testsuite name="a"><system-out>&secret;</system-out></testsuite>""").childText("system-out");
        } catch (XMLStreamException refused) {
            return;
        }
        assertThat(text).isNull();
    }

    @Test
    void longLogsWithEscapedCharactersAreRead() throws Exception {
        String line = "&lt;order id=&quot;1&quot;&gt; &amp; more\n";
        var root = xml("<testsuite><system-out>" + line.repeat(300_000) + "</system-out></testsuite>");

        assertThat(root.childText("system-out")).hasSize("<order id=\"1\"> & more\n".length() * 300_000);
    }

    // --- helpers

    private static Report junit(String file) throws Exception {
        return junitText(read(file));
    }

    private static Report junitText(String text) throws Exception {
        return new JUnitXmlParser(WARSAW, new Report.Keys()).parse(xml(text));
    }

    private static Report testNg(String file) throws Exception {
        return new TestNgXmlParser(WARSAW, new Report.Keys()).parse(xml(read(file)));
    }

    private static XmlElement xml(String text) throws XMLStreamException {
        return XmlElement.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    static String read(String file) throws IOException {
        try (var in = ParserTest.class.getResourceAsStream("/reports/" + file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Report.Test test(Report report, String method) {
        var found = report.tests().stream().filter(t -> method.equals(t.description().methodName())).toList();
        assertThat(found).as(method).hasSize(1);
        return found.getFirst();
    }

    private static Report.Test named(Report report, String displayName) {
        return report.tests().stream().filter(t -> displayName.equals(t.description().displayName())).findFirst()
                .orElseThrow();
    }

    private static NewResult.NewSkip skip(Report report, String method) {
        return test(report, method).attempts().getFirst().result().skip();
    }

    private static List<TestStatus> attempts(Report.Test test) {
        return test.attempts().stream().map(a -> a.result().status()).toList();
    }

    private static TestStatus statusOf(Report.Test test) {
        return test.attempts().getLast().result().status();
    }

    private static Map<TestStatus, Long> statuses(Report report) {
        return report.tests().stream().collect(Collectors.groupingBy(ParserTest::statusOf, Collectors.counting()));
    }
}
