package io.github.reporting.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import com.jayway.jsonpath.JsonPath;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

@ServerTest
class RunApiIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    JsonMapper json;

    /** A new suite for every test, because all tests share one database. */
    private final String suite = "suite-" + UUID.randomUUID();

    // --- run index

    @Test
    void parallelRunsGetDifferentIndexes() throws Exception {
        var indexes = inParallel(50, i -> startRun());

        assertThat(indexes).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 50).boxed().toList());
    }

    @Test
    void sameExternalKeyGivesTheSameRun() throws Exception {
        var indexes = inParallel(10, i -> index(call(post(runs()), """
                {"framework":"JUNIT","externalKey":"build-7"}""")));

        assertThat(indexes).hasSize(10).containsOnly(indexes.getFirst());
        assertThat(JsonPath.<Integer>read(read(runs()), "$.totalItems")).isEqualTo(1);
    }

    @Test
    void sameExternalKeyInAnotherSuiteIsAnotherRun() throws Exception {
        String body = """
                {"framework":"JUNIT","externalKey":"build-7"}""";

        assertThat(call(post(runs()), body).getStatus()).isEqualTo(201);
        assertThat(call(post(runs()), body).getStatus()).isEqualTo(200);
        assertThat(call(post("/api/v1/suites/" + suite + "-b/runs"), body).getStatus()).isEqualTo(201);
    }

    // --- results

    @Test
    void failureIsInTheDatabaseWhenTheServerAnswers() throws Exception {
        int run = startRun();

        var response = send(run, failed("CheckoutTest#pay", 1), new MockMultipartFile("files", "C:\\shots\\pay.png",
                "image/png", PNG));
        assertThat(response.getStatus()).isEqualTo(200);

        // Directly from MongoDB, not through the API.
        var saved = mongo.getCollection("test_results").find(new Document("testKey", "CheckoutTest#pay")
                .append("runId", runId(run))).first();
        assertThat(saved).isNotNull();
        var attempt = saved.getList("attempts", Document.class).getFirst();
        assertThat(attempt.get("failure", Document.class).get("stackTrace", Document.class).getString("text"))
                .isEqualTo("java.lang.AssertionError\n\tat CheckoutTest.pay(CheckoutTest.java:112)");
        var screenshot = attempt.getList("attachments", Document.class).getFirst();
        assertThat(screenshot.getString("name")).isEqualTo("pay.png");
        assertThat(mongo.getCollection("files.files").countDocuments(
                new Document("_id", screenshot.getObjectId("fileId")))).isEqualTo(1);

        // And through the API.
        var file = mvc.perform(get("/api/v1/files/" + screenshot.getObjectId("fileId"))).andReturn().getResponse();
        assertThat(file.getContentType()).isEqualTo("image/png");
        assertThat(file.getContentAsByteArray()).isEqualTo(PNG);
    }

    @Test
    void repeatedAttemptIsStoredOnce() throws Exception {
        int run = startRun();
        var screenshot = new MockMultipartFile("files", "pay.png", "image/png", PNG);

        var stored = inParallel(10, i -> JsonPath.<Boolean>read(
                send(run, failed("CheckoutTest#pay", 1), screenshot).getContentAsString(), "$.stored"));

        assertThat(stored).containsOnlyOnce(true);
        String results = read(run(run) + "/results");
        assertThat(JsonPath.<List<?>>read(results, "$")).hasSize(1);
        assertThat(JsonPath.<List<?>>read(results, "$[0].attempts")).hasSize(1);
        // Files of the refused copies are removed.
        assertThat(mongo.getCollection("files.files").countDocuments(new Document("metadata.runId", runId(run))))
                .isEqualTo(1);
    }

    @Test
    void retriedTestIsOneFlakyResult() throws Exception {
        int run = startRun();

        // The order can be mixed up by the client's queue.
        send(run, result("CheckoutTest#pay", 2, "PASSED"));
        send(run, failed("CheckoutTest#pay", 1));

        String results = read(run(run) + "/results");
        assertThat(JsonPath.<List<Integer>>read(results, "$[*].attempts[*].number")).containsExactly(1, 2);
        assertThat(JsonPath.<String>read(results, "$[0].status")).isEqualTo("PASSED");
        assertThat(JsonPath.<Boolean>read(results, "$[0].flaky")).isTrue();
        assertTotals(run, Map.of("total", 1, "passed", 1, "failed", 0, "errors", 0, "flaky", 1));
    }

    @Test
    void parallelAttemptsOfOneTestAreAllKept() throws Exception {
        int run = startRun();

        inParallel(10, i -> send(run, failed("CheckoutTest#pay", i + 1)).getStatus());

        assertThat(JsonPath.<List<Integer>>read(read(run(run) + "/results"), "$[0].attempts[*].number"))
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
    }

    @Test
    void finalStatusReplacesRunningButNotTheOtherWay() throws Exception {
        int run = startRun();

        send(run, result("A#a", 1, "RUNNING"));
        assertTotals(run, Map.of("total", 1, "running", 1));
        send(run, result("A#a", 1, "PASSED"));
        send(run, result("A#a", 1, "RUNNING"));

        assertTotals(run, Map.of("total", 1, "running", 0, "passed", 1));
    }

    @Test
    void filesOfAReplacedRunningAttemptAreDeleted() throws Exception {
        int run = startRun();
        var running = result("A#a", 1, "RUNNING");
        attempt(running).put("stdout", "a".repeat(100_000));
        send(run, running, new MockMultipartFile("files", "before.png", "image/png", PNG));
        assertThat(fileNames(run)).containsExactlyInAnyOrder("stdout.txt", "before.png");

        // A repeated "running" changes nothing and leaves nothing behind.
        send(run, running, new MockMultipartFile("files", "before.png", "image/png", PNG));
        assertThat(fileNames(run)).containsExactlyInAnyOrder("stdout.txt", "before.png");

        send(run, result("A#a", 1, "PASSED"), new MockMultipartFile("files", "after.png", "image/png", PNG));

        assertThat(fileNames(run)).containsExactly("after.png");
        assertThat(JsonPath.<List<String>>read(read(run(run) + "/results"), "$[0].attempts[*].attachments[*].name"))
                .containsExactly("after.png");
    }

    @Test
    void manyAttemptsWithLongLogsFitInOneResult() throws Exception {
        int run = startRun();
        String log = "x".repeat(65_000);

        for (int number = 1; number <= 100; number++) {
            var body = result("A#a", number, "FAILED");
            attempt(body).put("failure", Map.of("kind", "ERROR", "message", log, "stackTrace", log));
            attempt(body).put("skip", Map.of("details", log));
            attempt(body).put("stdout", log);
            attempt(body).put("stderr", log);
            assertThat(send(run, body).getStatus()).as("attempt " + number).isEqualTo(200);
        }

        String id = JsonPath.read(read(run(run) + "/results"), "$[0].id");
        String saved = read(run(run) + "/results/" + id);
        assertThat(JsonPath.<List<?>>read(saved, "$.attempts")).hasSize(100);
        // The first attempts keep their text in the document, and the last one is still complete in its file.
        assertThat(JsonPath.<String>read(saved, "$.attempts[0].stdout.text")).isEqualTo(log);
        String fileId = JsonPath.read(saved, "$.attempts[99].stdout.fileId");
        assertThat(mvc.perform(get("/api/v1/files/" + fileId)).andReturn().getResponse().getContentAsString())
                .isEqualTo(log);
    }

    @Test
    void resultThatIsTooLargeForMongoIsRefusedClearly() throws Exception {
        int run = startRun();
        var body = result("A#a", 1, "PASSED");
        body.put("parameters", List.of("x".repeat(17 * 1024 * 1024)));
        attempt(body).put("stdout", "a".repeat(100_000));

        assertThat(send(run, body).getStatus()).isEqualTo(413);
        assertThat(fileNames(run)).isEmpty();
    }

    @Test
    void longLogIsReturnedComplete() throws Exception {
        int run = startRun();
        String log = "żółw 0123456789\n".repeat(20 * 1024 * 1024 / 19 + 1);
        int bytes = log.getBytes(StandardCharsets.UTF_8).length;
        assertThat(bytes).isGreaterThan(20 * 1024 * 1024);

        var body = result("A#a", 1, "PASSED");
        attempt(body).put("stdout", log);
        assertThat(send(run, body).getStatus()).isEqualTo(200);

        String summary = read(run(run) + "/results");
        assertThat(summary.length()).isLessThan(2000);
        String id = JsonPath.read(summary, "$[0].id");
        String detail = read(run(run) + "/results/" + id);
        assertThat(JsonPath.<Integer>read(detail, "$.attempts[0].stdout.sizeBytes")).isEqualTo(bytes);
        assertThat(log).startsWith(JsonPath.<String>read(detail, "$.attempts[0].stdout.text"));

        var file = mvc.perform(get("/api/v1/files/" + JsonPath.read(detail, "$.attempts[0].stdout.fileId")))
                .andReturn().getResponse();
        assertThat(file.getContentAsString()).isEqualTo(log);
    }

    @Test
    void allDescriptionFieldsAreKept() throws Exception {
        int run = startRun();
        var body = result("A#a", 1, "SKIPPED");
        body.putAll(Map.of("container", "Regression", "className", "com.acme.A", "methodName", "a",
                "signature", "a(java.lang.String)", "description", "Checks a", "tags", List.of("smoke"),
                "dependsOnMethods", List.of("b"), "dependsOnGroups", List.of("setup"), "dataProvider", "names"));
        body.put("parameters", Arrays.asList("x", null));
        body.put("extra", List.of(Map.of("name", "java.version", "value", "25")));
        attempt(body).put("sourceStatus", "SKIP");
        attempt(body).put("skip", Map.of("reason", "Not ready", "details", "SkipException"));
        attempt(body).put("startedAt", "2026-10-07T21:04:05+02:00");
        attempt(body).put("finishedAt", "2026-10-07T19:04:06.500Z");
        send(run, body);

        String id = JsonPath.read(read(run(run) + "/results"), "$[0].id");
        String saved = read(run(run) + "/results/" + id);

        for (String field : List.of("container", "className", "methodName", "signature", "description", "parameters",
                "tags", "dependsOnMethods", "dependsOnGroups", "dataProvider", "extra")) {
            assertThat(JsonPath.<Object>read(saved, "$." + field)).as(field).isEqualTo(body.get(field));
        }
        assertThat(JsonPath.<String>read(saved, "$.attempts[0].sourceStatus")).isEqualTo("SKIP");
        assertThat(JsonPath.<String>read(saved, "$.attempts[0].skip.reason")).isEqualTo("Not ready");
        assertThat(JsonPath.<String>read(saved, "$.attempts[0].skip.details.text")).isEqualTo("SkipException");
        assertThat(JsonPath.<String>read(saved, "$.startedAt")).isEqualTo("2026-10-07T19:04:05Z");
        assertThat(JsonPath.<Integer>read(saved, "$.durationMs")).isEqualTo(1500);
    }

    // --- finished flag

    @Test
    void finishedFlagIsFalseUntilTheFinishCall() throws Exception {
        int run = index(call(post(runs()), """
                {"framework":"TESTNG","startedAt":"2026-10-07T19:00:00Z"}"""));
        send(run, failed("A#a", 1));
        send(run, result("A#b", 1, "PASSED"));
        String before = read(run(run));
        assertThat(JsonPath.<Boolean>read(before, "$.finished")).isFalse();
        assertThat(JsonPath.<Object>read(before, "$.outcome")).isNull();

        String finished = call(post(run(run) + "/finish"), """
                {"finishedAt":"2026-10-07T19:01:37Z"}""").getContentAsString();

        assertThat(JsonPath.<Boolean>read(finished, "$.finished")).isTrue();
        assertThat(JsonPath.<String>read(finished, "$.outcome")).isEqualTo("FAILED");
        assertThat(JsonPath.<Integer>read(finished, "$.durationMs")).isEqualTo(97_000);
        assertTotals(run, Map.of("total", 2, "passed", 1, "failed", 1, "errors", 1));

        // Repeating it changes nothing, and results are refused.
        assertThat(call(post(run(run) + "/finish"), null).getContentAsString()).isEqualTo(finished);
        var refused = send(run, result("A#c", 1, "PASSED"));
        assertThat(refused.getStatus()).isEqualTo(409);
        assertThat(refused.getContentType()).startsWith("application/problem+json");
        assertThat(call(post(run(run) + "/heartbeat"), null).getStatus()).isEqualTo(409);
        assertThat(read(run(run))).isEqualTo(finished);
    }

    @Test
    void runCanBeFinishedByItsKey() throws Exception {
        call(post(runs()), "{\"framework\":\"JUNIT\",\"externalKey\":\"build-7\"}");

        assertThat(call(post(runs() + "/finish?externalKey=build-8"), null).getStatus()).isEqualTo(404);
        assertThat(JsonPath.<Boolean>read(call(post(runs() + "/finish?externalKey=build-7"), null)
                .getContentAsString(), "$.finished")).isTrue();
    }

    @Test
    void outcomeNeverLooksPassedByMistake() throws Exception {
        assertThat(outcomeWith()).isEqualTo("EMPTY");
        assertThat(outcomeWith(result("A#a", 1, "PASSED"), result("A#b", 1, "SKIPPED"))).isEqualTo("PASSED");
        // Never reported its end.
        assertThat(outcomeWith(result("A#a", 1, "RUNNING"))).isEqualTo("FAILED");
        var setUp = failed("A#setUp", 1);
        setUp.put("configMethod", true);
        assertThat(outcomeWith(result("A#a", 1, "PASSED"), setUp)).isEqualTo("FAILED");
    }

    @Test
    void totalsIncludeEveryAcceptedResultWhenFinishComesAtTheSameTime() throws Exception {
        int allAccepted = 0;
        for (int round = 0; round < 100; round++) {
            int run = startRun();
            var statuses = inParallel(12, i -> i == 6
                    ? call(post(run(run) + "/finish"), null).getStatus() * 1000
                    : send(run, result("A#" + i, 1, "PASSED")).getStatus());

            int accepted = (int) statuses.stream().filter(s -> s == 200).count();
            assertThat(statuses).containsOnlyOnce(200_000).allMatch(s -> List.of(200, 409, 200_000).contains(s));
            assertTotals(run, Map.of("total", accepted));
            allAccepted += accepted;
        }
        assertThat(allAccepted).isPositive();
    }

    @Test
    void heartbeatUpdatesTheLastActivity() throws Exception {
        int run = startRun();
        String before = JsonPath.read(read(run(run)), "$.lastActivityAt");
        Thread.sleep(5);

        assertThat(call(post(run(run) + "/heartbeat"), null).getStatus()).isEqualTo(204);

        assertThat(JsonPath.<String>read(read(run(run)), "$.lastActivityAt")).isGreaterThan(before);
    }

    // --- reading

    @Test
    void timeFrameIncludesFromAndExcludesTo() throws Exception {
        for (String start : List.of("2026-10-01T00:00:00Z", "2026-10-02T12:00:00Z", "2026-10-03T00:00:00Z")) {
            call(post(runs()), "{\"framework\":\"JUNIT\",\"startedAt\":\"" + start + "\"}");
        }

        assertThat(indexes("?from=2026-10-01T00:00:00Z&to=2026-10-03T00:00:00Z")).containsExactly(2, 1);
        assertThat(indexes("?from=2026-10-01T00:00:00.001Z")).containsExactly(3, 2);
        assertThat(indexes("?to=2026-10-01T00:00:00.001Z")).containsExactly(1);
        assertThat(indexes("")).containsExactly(3, 2, 1);
        assertThat(indexes("?size=1&page=1")).containsExactly(2);

        call(post(run(2) + "/finish"), null);
        assertThat(indexes("?finished=true")).containsExactly(2);
        assertThat(indexes("?finished=false")).containsExactly(3, 1);
        assertThat(indexes("?outcome=EMPTY")).containsExactly(2);
    }

    @Test
    void latestRunAndSuiteList() throws Exception {
        startRun();
        startRun();

        assertThat(JsonPath.<Integer>read(read(runs() + "/latest"), "$.runIndex")).isEqualTo(2);
        assertThat(JsonPath.<List<Integer>>read(read("/api/v1/suites"),
                "$[?(@.name == '" + suite + "')].latestRun.runIndex")).containsExactly(2);
    }

    @Test
    void changesContainOnlyNewResults() throws Exception {
        int run = startRun();
        send(run, result("A#old", 1, "PASSED"));
        mongo.getCollection("test_results").updateOne(new Document("runId", runId(run)), new Document("$set",
                new Document("updatedAt", Date.from(Instant.now().minusSeconds(60)))));

        String all = read(run(run) + "/changes");
        assertThat(JsonPath.<List<String>>read(all, "$.results[*].testKey")).containsExactly("A#old");

        send(run, failed("A#new", 1));
        String changes = read(run(run) + "/changes?since=" + JsonPath.read(all, "$.serverTime"));

        assertThat(JsonPath.<List<String>>read(changes, "$.results[*].testKey")).containsExactly("A#new");
        assertThat(JsonPath.<Integer>read(changes, "$.run.totals.total")).isEqualTo(2);
        assertThat(JsonPath.<Boolean>read(changes, "$.run.finished")).isFalse();
    }

    @Test
    void resultsCanBeFilteredByStatus() throws Exception {
        int run = startRun();
        send(run, failed("A#a", 1));
        send(run, result("A#b", 1, "PASSED"));

        assertThat(JsonPath.<List<String>>read(read(run(run) + "/results?status=FAILED"), "$[*].testKey"))
                .containsExactly("A#a");
    }

    // --- safety

    @Test
    void sendingNeedsAKeyAndReadingDoesNot() throws Exception {
        var request = post(runs()).contentType("application/json").content("{\"framework\":\"JUNIT\"}");

        assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(request.header("X-Api-Key", "wrong")).andReturn().getResponse().getStatus())
                .isEqualTo(401);
        assertThat(mvc.perform(get("/api/v1/suites")).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void filesThatCanContainScriptsAreDownloaded() throws Exception {
        int run = startRun();
        send(run, failed("A#a", 1), new MockMultipartFile("files", "a.svg", "image/svg+xml", "<svg/>".getBytes()));
        String id = JsonPath.read(read(run(run) + "/results"), "$[0].attempts[0].attachments[0].fileId");

        var file = mvc.perform(get("/api/v1/files/" + id)).andReturn().getResponse();

        assertThat(file.getContentType()).isEqualTo("application/octet-stream");
        assertThat(file.getHeader("Content-Disposition")).startsWith("attachment");
        assertThat(file.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void wrongRequestsGetAClearStatus() throws Exception {
        String valid = "{\"framework\":\"JUNIT\"}";
        assertThat(call(post("/api/v1/suites/{s}/runs", "my suite"), valid).getStatus()).isEqualTo(400);
        assertThat(call(post(runs()), "{}").getStatus()).isEqualTo(400);
        assertThat(call(post(runs()), "{\"framework\":\"OTHERS\"}").getStatus()).isEqualTo(400);

        int run = startRun();
        assertThat(send(run, result("", 1, "PASSED")).getStatus()).isEqualTo(400);
        assertThat(send(run, result("A#a", 0, "PASSED")).getStatus()).isEqualTo(400);
        assertThat(send(99, result("A#a", 1, "PASSED")).getStatus()).isEqualTo(404);

        for (String missing : List.of(run(99), run(run) + "/results/nothing", "/api/v1/files/nothing",
                "/api/v1/files/0123456789abcdef01234567", "/api/v1/suites/no-such-suite/runs")) {
            assertThat(mvc.perform(get(missing)).andReturn().getResponse().getStatus()).as(missing).isEqualTo(404);
        }
        assertThat(mvc.perform(get(runs() + "?from=yesterday")).andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(mvc.perform(get(runs() + "?size=100000")).andReturn().getResponse().getStatus()).isEqualTo(400);
    }

    // --- helpers

    private String runs() {
        return "/api/v1/suites/" + suite + "/runs";
    }

    private String run(int index) {
        return runs() + "/" + index;
    }

    private int startRun() throws Exception {
        return index(call(post(runs()), "{\"framework\":\"JUNIT\"}"));
    }

    private static int index(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.runIndex");
    }

    private List<String> fileNames(int run) {
        return mongo.getCollection("files.files").find(new Document("metadata.runId", runId(run)))
                .map(file -> file.getString("filename")).into(new ArrayList<>());
    }

    private Object runId(int index) {
        return mongo.getCollection("runs").find(new Document("suiteName", suite).append("runIndex", index)).first()
                .get("_id");
    }

    private MockHttpServletResponse call(AbstractMockHttpServletRequestBuilder<?> request, String body)
            throws Exception {
        request.header("X-Api-Key", ServerTest.API_KEY);
        if (body != null) {
            request.contentType("application/json").content(body);
        }
        var response = mvc.perform(request).andReturn().getResponse();
        response.setCharacterEncoding("UTF-8");
        return response;
    }

    private MockHttpServletResponse send(int run, Map<String, Object> result, MockMultipartFile... files)
            throws Exception {
        if (files.length == 0) {
            return call(post(run(run) + "/results"), json.writeValueAsString(result));
        }
        var request = multipart(run(run) + "/results")
                .file(new MockMultipartFile("result", "", "application/json", json.writeValueAsBytes(result)));
        for (var file : files) {
            request.file(file);
        }
        return call(request, null);
    }

    private String read(String path) throws Exception {
        var response = mvc.perform(get(path)).andReturn().getResponse();
        assertThat(response.getStatus()).as(path).isEqualTo(200);
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private List<Integer> indexes(String query) throws Exception {
        return JsonPath.read(read(runs() + query), "$.items[*].runIndex");
    }

    @SafeVarargs
    private String outcomeWith(Map<String, Object>... results) throws Exception {
        int run = startRun();
        for (var result : results) {
            send(run, result);
        }
        return JsonPath.read(call(post(run(run) + "/finish"), null).getContentAsString(), "$.outcome");
    }

    private void assertTotals(int run, Map<String, Integer> expected) throws Exception {
        assertThat(JsonPath.<Map<String, Integer>>read(read(run(run)), "$.totals")).containsAllEntriesOf(expected);
    }

    private static Map<String, Object> result(String testKey, int attempt, String status) {
        var details = new HashMap<String, Object>(Map.of("number", attempt, "status", status));
        return new HashMap<>(Map.of("testKey", testKey, "attempt", details));
    }

    private static Map<String, Object> failed(String testKey, int attempt) {
        var result = result(testKey, attempt, "FAILED");
        attempt(result).put("failure", Map.of("kind", "ERROR", "type", "java.lang.AssertionError", "message", "wrong",
                "stackTrace", "java.lang.AssertionError\n\tat CheckoutTest.pay(CheckoutTest.java:112)"));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> attempt(Map<String, Object> result) {
        return (Map<String, Object>) result.get("attempt");
    }

    private interface Task<T> {
        T run(int i) throws Exception;
    }

    private static <T> List<T> inParallel(int count, Task<T> task) throws Exception {
        try (var executor = Executors.newFixedThreadPool(count)) {
            var calls = IntStream.range(0, count).<Callable<T>>mapToObj(i -> () -> task.run(i)).toList();
            var results = new ArrayList<T>();
            for (var future : executor.invokeAll(calls)) {
                results.add(future.get());
            }
            return results;
        }
    }
}
