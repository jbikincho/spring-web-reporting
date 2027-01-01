package io.github.reporting.server.importer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.jayway.jsonpath.JsonPath;
import io.github.reporting.server.ServerTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

/** Import of report files over HTTP. */
@ServerTest
class ImportApiIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    @Autowired
    MockMvc mvc;

    private final String suite = "suite-" + UUID.randomUUID();

    @Test
    void junitFilesWithScreenshotsBecomeOneFinishedRun() throws Exception {
        String run = imported(Map.of("title", "Nightly", "timezone", "Europe/Warsaw", "meta", "Browsers=Chrome, Firefox"),
                report("northwind/TEST-com.northwind.ui.LoginTest.xml"),
                report("northwind/TEST-com.northwind.ui.CheckoutTest.xml"),
                report("northwind/TEST-com.northwind.ui.SearchTest.xml"),
                attachment("CheckoutTest_payWithExpiredCard_2026-10-07T21-04-12.png"),
                attachment("CheckoutTest_applyDiscountCode.png"),
                attachment("CheckoutTest_retryShipmentQuote-attempt1.png"),
                attachment("LoginTest.loginWithValidCredentials.png"));

        assertThat(run).contains("\"finished\":true", "\"outcome\":\"FAILED\"", "\"framework\":\"JUNIT\"",
                "\"title\":\"Nightly\"", "\"hostname\":\"ci-runner-07\"",
                "{\"name\":\"Browsers\",\"value\":\"Chrome, Firefox\"}", "\"startedAt\":\"2026-10-07T19:02:58Z\"",
                "\"finishedAt\":\"2026-10-07T19:04:44.660Z\"", "\"warnings\":[]");
        assertTotals(run, Map.of("total", 15, "passed", 8, "failed", 4, "errors", 1, "skipped", 3, "flaky", 1));

        // By marker, by name, by logged path and by property
        assertThat(files("payWithExpiredCard", 0)).containsExactly("CheckoutTest_payWithExpiredCard_2026-10-07T21-04-12.png");
        assertThat(files("applyDiscountCode", 0)).containsExactly("CheckoutTest_applyDiscountCode.png");
        assertThat(files("retryShipmentQuote", 0)).containsExactly("CheckoutTest_retryShipmentQuote-attempt1.png");
        assertThat(files("retryShipmentQuote", 1)).isEmpty();
        assertThat(files("loginWithValidCredentials", 0)).containsExactly("LoginTest.loginWithValidCredentials.png");
        assertThat(JsonPath.<List<String>>read(result("filterByPriceRange"), "$.attempts[0].missingAttachments"))
                .containsExactly("target/screenshots/SearchTest/filterByPriceRange.png");
    }

    @Test
    void classDataAndOriginalFilesAreKept() throws Exception {
        String run = imported(Map.of(), report("gradle/TEST-shop.CartTest.xml"));

        String containers = read("/runs/1/containers");
        assertThat(JsonPath.<String>read(containers, "$[0].name")).isEqualTo("shop.CartTest");
        assertThat(JsonPath.<String>read(containers, "$[0].stdout.text")).isEqualTo("Adding an item\n");
        assertThat(JsonPath.<String>read(run, "$.rawReports[0].name")).isEqualTo("TEST-shop.CartTest.xml");
        String fileId = JsonPath.read(run, "$.rawReports[0].fileId");
        var original = mvc.perform(get("/api/v1/files/" + fileId)).andReturn().getResponse();
        assertThat(original.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(ParserTest.read("gradle/TEST-shop.CartTest.xml"));

        assertThat(page("/runs/1")).contains("Classes and report files");
        assertThat(page("/runs/1/files")).contains("TEST-shop.CartTest.xml", "shop.CartTest", "Adding an item");
    }

    @Test
    void zipWithAWholeFolder() throws Exception {
        // Surefire writes the same TestNG tests twice, and other files too.
        String run = imported(Map.of(), new MockMultipartFile("results", "reports.zip", "application/zip", zip(Map.of(
                "surefire-reports/testng-results.xml", ParserTest.read("testng-results.xml").getBytes(StandardCharsets.UTF_8),
                "surefire-reports/TEST-TestSuite.xml", ParserTest.read("testng-as-junit.xml").getBytes(StandardCharsets.UTF_8),
                "surefire-reports/testng-failed.xml", "<suite/>".getBytes(),
                "surefire-reports/index.html", "<html>".getBytes(),
                "screenshots/CartTest_totalIsWrong.png", PNG))));

        assertThat(run).contains("\"framework\":\"TESTNG\"", "\"warnings\":[]");
        assertTotals(run, Map.of("total", 20, "passed", 12, "failed", 3, "skipped", 5, "flaky", 2, "configFailed", 1));
        assertThat(files("totalIsWrong", 0)).containsExactly("CartTest_totalIsWrong.png");
    }

    @Test
    void playwrightFilesWithTheSameNameAreToldApartByTheirFolder() throws Exception {
        String json = ParserTest.read("playwright.json");
        List<String> paths = JsonPath.read(json, "$..attachments[?(@.contentType == 'image/png')].path");
        var content = new java.util.HashMap<String, byte[]>();
        paths.forEach(path -> content.put(path.replace("/builds/shop/", ""), PNG));
        content.put("report.json", json.getBytes(StandardCharsets.UTF_8));

        String run = imported(Map.of(), new MockMultipartFile("results", "playwright.zip", null, zip(content)));

        assertThat(run).contains("\"framework\":\"PLAYWRIGHT\"");
        assertTotals(run, Map.of("total", 13, "passed", 6, "failed", 3, "errors", 1, "skipped", 4, "flaky", 2));
        assertThat(paths).hasSizeGreaterThan(4);
        List<Integer> sizes = JsonPath.read(read("/runs/1/results"),
                "$[*].attempts[*].attachments[?(@.contentType == 'image/png')].size");
        assertThat(sizes).hasSameSizeAs(paths);
    }

    @Test
    void unreadableFilesAreListedAndTheOthersAreImported() throws Exception {
        String run = imported(Map.of(), report("surefire/TEST-shop.CartTest.xml"),
                new MockMultipartFile("results", "broken.xml", "text/xml", "<testsuite><testcase".getBytes()),
                new MockMultipartFile("results", "pom.xml", "text/xml", "<project/>".getBytes()),
                new MockMultipartFile("results", "notes.txt", "text/plain", "Hi".getBytes()));

        assertThat(JsonPath.<List<String>>read(run, "$.warnings")).hasSize(3)
                .anyMatch(w -> w.startsWith("broken.xml could not be read"))
                .contains("pom.xml is not a JUnit, TestNG or Playwright report")
                .anyMatch(w -> w.startsWith("notes.txt is not a report"));
        assertThat(page("/runs/1")).contains("pom.xml is not a JUnit, TestNG or Playwright report");
    }

    @Test
    void uploadWithoutAnyReportCreatesNoRun() throws Exception {
        var response = send(Map.of(), new MockMultipartFile("results", "pom.xml", "text/xml", "<project/>".getBytes()));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("pom.xml is not a JUnit, TestNG or Playwright report");
        assertThat(mvc.perform(get("/api/v1/suites/" + suite + "/runs/latest")).andReturn().getResponse().getStatus())
                .isEqualTo(404);
    }

    @Test
    void severalImportsShareOneRun() throws Exception {
        var shared = Map.of("externalKey", "build-7", "finish", "false");
        assertThat(imported(shared, report("surefire/TEST-shop.CartTest.xml"))).contains("\"finished\":false");
        String second = imported(shared, report("surefire/TEST-shop.DisabledClassTest.xml"),
                report("surefire/TEST-shop.CartTest.xml"));
        assertThat(JsonPath.<Integer>read(second, "$.runIndex")).isEqualTo(1);

        mvc.perform(post("/api/v1/suites/" + suite + "/runs/finish?externalKey=build-7")
                .header("X-Api-Key", ServerTest.API_KEY));

        String run = read("/runs/1");
        assertThat(run).contains("\"finished\":true", "results were already in the run and are ignored");
        assertTotals(run, Map.of("total", 14, "passed", 7, "failed", 3, "skipped", 4));
        assertThat(send(shared, report("surefire/TEST-shop.CrashTest.xml")).getStatus()).isEqualTo(409);
    }

    @Test
    void wrongRequests() throws Exception {
        var file = report("surefire/TEST-shop.CartTest.xml");
        assertThat(send(Map.of("timezone", "Mars"), file).getStatus()).isEqualTo(400);
        assertThat(send(Map.of("meta", "Branch"), file).getStatus()).isEqualTo(400);
        assertThat(send(Map.of("title", "x".repeat(301)), file).getStatus()).isEqualTo(400);
        assertThat(send(Map.of()).getStatus()).isEqualTo(400);
        assertThat(mvc.perform(multipart("/api/v1/suites/" + suite + "/imports").file(file)).andReturn().getResponse()
                .getStatus()).isEqualTo(401);
    }

    @Test
    void zipWithEnormousContentIsRefused() throws Exception {
        byte[] bomb = zip(Map.of("TEST-a.xml", new byte[51 * 1024 * 1024]));
        assertThat(bomb.length).isLessThan(100_000);

        var response = send(Map.of(), new MockMultipartFile("results", "bomb.zip", null, bomb));

        assertThat(response.getStatus()).isIn(400, 413);
    }

    // --- helpers

    private static MockMultipartFile report(String file) throws Exception {
        return new MockMultipartFile("results", file.substring(file.indexOf('/') + 1), "text/xml",
                ParserTest.read(file).getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile attachment(String name) {
        return new MockMultipartFile("attachments", name, "image/png", PNG);
    }

    private static byte[] zip(Map<String, byte[]> files) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
            }
        }
        return bytes.toByteArray();
    }

    private MockHttpServletResponse send(Map<String, String> parameters, MockMultipartFile... files) throws Exception {
        var request = multipart("/api/v1/suites/" + suite + "/imports");
        Arrays.stream(files).forEach(request::file);
        parameters.forEach(request::param);
        var response = mvc.perform(request.header("X-Api-Key", ServerTest.API_KEY)).andReturn().getResponse();
        response.setCharacterEncoding("UTF-8");
        return response;
    }

    private String imported(Map<String, String> parameters, MockMultipartFile... files) throws Exception {
        var response = send(parameters, files);
        assertThat(response.getStatus()).as(response.getContentAsString() + response.getErrorMessage()).isEqualTo(201);
        return response.getContentAsString();
    }

    private String read(String path) throws Exception {
        var response = mvc.perform(get("/api/v1/suites/" + suite + path)).andReturn().getResponse();
        assertThat(response.getStatus()).as(path).isEqualTo(200);
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private String page(String path) throws Exception {
        var response = mvc.perform(get("/suites/" + suite + path)).andReturn().getResponse();
        assertThat(response.getStatus()).as(path).isEqualTo(200);
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private String result(String method) throws Exception {
        List<String> ids = JsonPath.read(read("/runs/1/results"), "$[?(@.methodName == '" + method + "')].id");
        assertThat(ids).as(method).hasSize(1);
        return read("/runs/1/results/" + ids.getFirst());
    }

    private List<String> files(String method, int attempt) throws Exception {
        return JsonPath.read(result(method), "$.attempts[" + attempt + "].attachments[*].name");
    }

    private static void assertTotals(String run, Map<String, Integer> expected) {
        assertThat(JsonPath.<Map<String, Integer>>read(run, "$.totals")).containsAllEntriesOf(expected);
    }
}
