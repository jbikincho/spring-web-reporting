package io.github.reporting.server.importer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.jayway.jsonpath.JsonPath;
import io.github.reporting.server.ServerTest;
import io.github.reporting.server.run.Run;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

/** Import of report files over HTTP. */
@ServerTest
class ImportApiIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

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

    static Stream<Arguments> brokenFiles() {
        String declaration = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>";
        String test = "<testcase classname='a.B' name='x'/>";
        return Stream.of(
                arguments("empty.xml", new byte[0]),
                arguments("blank.xml", " \n ".getBytes()),
                arguments("only-declaration.xml", declaration.getBytes()),
                arguments("only-comment.xml", (declaration + "<!-- nothing -->").getBytes()),
                arguments("truncated.xml", ("<testsuite>" + test).getBytes()),
                arguments("wrong-end.xml", ("<testsuite>" + test + "</testsuites>").getBytes()),
                arguments("two-roots.xml", ("<testsuite>" + test + "</testsuite><testsuite/>").getBytes()),
                arguments("text-after-root.xml", ("<testsuite>" + test + "</testsuite> Done").getBytes()),
                arguments("wrong-bytes.xml", bytes(declaration + "<testsuite name='", 0xC3, 0x28, 0xFF, "'/>")),
                arguments("unknown-encoding.xml", "<?xml version='1.0' encoding='no-such'?><testsuite/>".getBytes()),
                arguments("other-encoding.xml", "<?xml version='1.0' encoding='UTF-16'?><testsuite/>".getBytes()),
                arguments("control-character.xml", bytes("<testsuite name='", 0x1B, 0x00, 0x01, "'/>")),
                arguments("binary.xml", new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 1, 2, 3}),
                arguments("very-deep.xml", ("<testsuite>".repeat(200_000) + "</testsuite>".repeat(200_000)).getBytes()),
                arguments("empty.json", new byte[0]),
                arguments("truncated.json", "{\"config\":{},\"suites\":[".getBytes()),
                arguments("wrong-bytes.json", bytes("{\"config\":{},\"suites\":[{\"title\":\"", 0xC3, 0x28, 0xFF, "\"}]}")));
    }

    /** A broken file is named in the answer. It never stops the import of the other files. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenFiles")
    void brokenFileIsAWarning(String name, byte[] content) throws Exception {
        var alone = send(Map.of(), new MockMultipartFile("results", name, null, content));
        assertThat(alone.getStatus()).isEqualTo(400);
        assertThat(alone.getContentAsString()).contains("No test report was found in the upload", name);

        var good = ParserTest.read("surefire/TEST-shop.CartTest.xml").getBytes(StandardCharsets.UTF_8);
        String run = imported(Map.of(), new MockMultipartFile("results", "reports.zip", null,
                zip(Map.of("reports/" + name, content, "reports/TEST-shop.CartTest.xml", good))));
        assertTotals(run, Map.of("total", 12));
        assertThat(JsonPath.<List<String>>read(run, "$.warnings")).singleElement().asString().startsWith("reports/" + name);
    }

    @Test
    void damagedEntriesOfAZipFile() throws Exception {
        byte[] good = ParserTest.read("surefire-cart-without-reruns.xml").getBytes(StandardCharsets.UTF_8);
        byte[] text = "0123456789".repeat(500).getBytes();
        var files = new LinkedHashMap<String, byte[]>();
        files.put("damaged.xml", text);
        files.put("CartTest_breaks.png", text);
        files.put("TEST-shop.CartTest.xml", good);
        byte[] zip = zip(files);
        // The compressed content follows each name for the first time. 0xFF is no valid start of it.
        for (String name : List.of("damaged.xml", "CartTest_breaks.png")) {
            int content = new String(zip, StandardCharsets.ISO_8859_1).indexOf(name) + name.length();
            Arrays.fill(zip, content, content + 8, (byte) 0xFF);
        }

        String run = imported(Map.of(), new MockMultipartFile("results", "reports.zip", null, zip));

        assertThat(run).contains("\"finished\":true");
        assertTotals(run, Map.of("total", 12));
        assertThat(JsonPath.<List<String>>read(run, "$.warnings")).anyMatch(w -> w.startsWith("damaged.xml could not be read"));
        assertThat(files("breaks", 0)).isEmpty();
        assertThat(JsonPath.<List<String>>read(result("breaks"), "$.attempts[0].missingAttachments"))
                .containsExactly("CartTest_breaks.png (could not be read)");
    }

    @Test
    void fileThatIsNoZip() throws Exception {
        var response = send(Map.of(), new MockMultipartFile("results", "reports.zip", null, "Hi".getBytes()));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("reports.zip is not a readable ZIP file");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{'config':{},'suites':[{}]}",
            "{'config':{},'suites':[1,null,'x']}",
            "{'config':{},'suites':[{'specs':[{'title':'x','tests':[{'results':[{'status':'passed'}]}]}]}]}",
            "{'config':{},'suites':[{'specs':[{'tests':[{'annotations':[{}],'results':[{}]}]}]}]}",
            "{'config':{},'suites':[{'specs':[{'tags':[null,{},1],'tests':[{'results':[{'status':'failed','errors':[{}],"
                    + "'steps':[{}],'attachments':[{},{'body':'%'}]}]}]}]}],'errors':[{}]}"})
    void jsonWithMissingFields(String json) throws Exception {
        imported(Map.of(), new MockMultipartFile("results", "report.json", null, json.replace('\'', '"').getBytes()),
                attachment("x.png"));
        page("/runs/1");
    }

    @Test
    void xmlWithMissingFields() throws Exception {
        String run = imported(Map.of(), xml("a.xml", "<testsuites/>"), xml("b.xml", "<testsuite><properties><property/>"
                        + "</properties><testcase><failure/><properties><property name=''/></properties></testcase></testsuite>"),
                xml("c.xml", "<testng-results><suite><groups><group><method/></group></groups><test><class><test-method>"
                        + "<params><param/></params><exception/><custom-attributes><custom-attribute/></custom-attributes>"
                        + "</test-method></class></test></suite></testng-results>"), attachment("x.png"));

        assertTotals(run, Map.of("passed", 1, "configFailed", 1));
        page("/runs/1");
        page("/runs/1/files");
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
        // TEST-shop.CartTest.xml was in both imports.
        assertThat(JsonPath.<List<String>>read(run, "$.rawReports[*].name"))
                .containsExactly("TEST-shop.CartTest.xml", "TEST-shop.DisabledClassTest.xml");
        assertThat(JsonPath.<List<String>>read(read("/runs/1/containers"), "$[*].name"))
                .containsExactlyInAnyOrder("shop.CartTest", "shop.DisabledClassTest");
        assertTotals(run, Map.of("total", 14, "passed", 7, "failed", 3, "skipped", 4));
        assertThat(send(shared, report("surefire/TEST-shop.CrashTest.xml")).getStatus()).isEqualTo(409);
    }

    /** A client that got no answer sends everything again, maybe while the first request is still running. */
    @Test
    void sameImportAtTheSameTime() throws Exception {
        var shared = Map.of("externalKey", "build-8", "finish", "false");
        try (var clients = Executors.newFixedThreadPool(4)) {
            var requests = clients.invokeAll(Collections.nCopies(8, () -> send(shared,
                    report("gradle/TEST-shop.CartTest.xml"), report("gradle/TEST-shop.CrashTest.xml")).getStatus()));
            for (var request : requests) {
                assertThat(request.get()).isEqualTo(201);
            }
        }

        // Requests that start a run at the same time can skip a number.
        String run = read("/runs/latest");
        assertThat(JsonPath.<List<String>>read(run, "$.rawReports[*].name"))
                .containsExactlyInAnyOrder("TEST-shop.CartTest.xml", "TEST-shop.CrashTest.xml");
        assertThat(JsonPath.<List<String>>read(read("/runs/" + JsonPath.<Integer>read(run, "$.runIndex") + "/containers"), "$[*].name"))
                .containsExactly("shop.CartTest", "shop.CrashTest");
        // No file is left behind: the two reports, and nothing for the short logs.
        var runId = mongo.findOne(Query.query(Criteria.where("suiteName").is(suite)), Run.class).id();
        assertThat(mongo.count(Query.query(Criteria.where("metadata.runId").is(runId)), "files.files")).isEqualTo(2);
    }

    @Test
    void sameFileTwiceInOneUpload() throws Exception {
        String run = imported(Map.of(), report("gradle/TEST-shop.CrashTest.xml"), report("gradle/TEST-shop.CrashTest.xml"));

        assertThat(JsonPath.<List<Object>>read(run, "$.rawReports")).hasSize(1);
        // The file has two tests.
        assertTotals(run, Map.of("total", 2));
    }

    /** Small files can need a lot of memory. */
    @Test
    void filesWithTooManyElementsAreNotRead() throws Exception {
        var response = send(Map.of(), new MockMultipartFile("results", "many.zip", null, zip(Map.of(
                "many.xml", ("<testsuite>" + "<a/>".repeat(1_000_001) + "</testsuite>").getBytes(),
                "many.json", ("{\"config\":{},\"suites\":[" + "1,".repeat(5_000_001) + "1]}").getBytes()))));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("many.xml could not be read: The file has more than 1000000",
                "many.json could not be read");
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

    private static MockMultipartFile xml(String name, String content) {
        return new MockMultipartFile("results", name, "text/xml", content.getBytes(StandardCharsets.UTF_8));
    }

    /** Texts, and numbers as single bytes. */
    private static byte[] bytes(Object... parts) {
        var all = new ByteArrayOutputStream();
        for (Object part : parts) {
            if (part instanceof Integer b) {
                all.write(b);
            } else {
                all.writeBytes(part.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        return all.toByteArray();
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
