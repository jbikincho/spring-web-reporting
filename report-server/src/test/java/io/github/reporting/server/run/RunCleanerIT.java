package io.github.reporting.server.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

import io.github.reporting.server.ReportProperties;
import io.github.reporting.server.ServerTest;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.web.servlet.MockMvc;

@ServerTest
class RunCleanerIT {

    private static final String LONG = "A long log line\n".repeat(10_000);

    @Autowired
    RunService runs;

    @Autowired
    ResultService results;

    @Autowired
    ImportStore imports;

    @Autowired
    FileStore files;

    @Autowired
    RunCleaner cleaner;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    MockMvc mvc;

    private final String suite = "suite-" + UUID.randomUUID();
    private final Instant now = Instant.now();

    @Test
    void onlyRunsOlderThanOneYearAreDeleted() {
        var old = fullRun(366);
        var younger = fullRun(364);
        long filesOfYounger = filesOf(younger);

        cleaner.deleteOldRuns(now);

        assertThat(dataOf(old)).isZero();
        assertThat(mongo.findById(younger.id(), Run.class)).isNotNull();
        assertThat(filesOfYounger).isEqualTo(8);
        assertThat(filesOf(younger)).isEqualTo(8);
        // The numbers go on.
        assertThat(start().runIndex()).isEqualTo(3);
    }

    /** Old reports can be imported, and a test process can be very slow. */
    @Test
    void oldRunThatStillReceivesResultsIsKept() {
        var run = fullRun(400);
        runs.touch(suite, run.runIndex());

        cleaner.deleteOldRuns(now);

        assertThat(mongo.findById(run.id(), Run.class)).isNotNull();
    }

    /** The run was found as old, and then a result arrives before it is deleted. */
    @Test
    void runThatBecomesActiveDuringTheCleanupIsKept() {
        var run = fullRun(366);
        long data = dataOf(run);
        var old = cleaner.oldRuns(now);
        assertThat(mongo.findDistinct(query(old), "_id", Run.class, ObjectId.class)).contains(run.id());

        add(run, "late", new NewResult.NewAttempt(1, TestStatus.PASSED, null, null, null, null, null, null, null, null,
                null), List.of());

        assertThat(cleaner.deleteIfStill(old, run.id())).isFalse();
        assertThat(dataOf(run)).isEqualTo(data + 1);
    }

    /** From the moment the deletion starts, the run takes no results. The server can stop before it ends. */
    @Test
    void interruptedDeletionIsCompleted() {
        var run = fullRun(1);
        mongo.updateFirst(query(where("_id").is(run.id())), new Update().set("deleting", true), Run.class);

        assertThatThrownBy(() -> runs.touch(suite, run.runIndex())).isInstanceOf(RunNotFoundException.class);
        new RunCleaner(mongo, files, runs, new ReportProperties(false, null, false, false, 0)).deleteOldRuns(now);

        assertThat(dataOf(run)).isZero();
    }

    /** Results arrive while the job runs. Each run is either kept with all its data, or deleted completely. */
    @Test
    void cleanupAndResultsAtTheSameTime() throws Exception {
        var all = new ArrayList<Run>();
        for (int i = 0; i < 40; i++) {
            all.add(fullRun(366));
        }
        var accepted = ConcurrentHashMap.<ObjectId>newKeySet();
        try (var threads = Executors.newFixedThreadPool(4)) {
            for (var run : all.reversed()) {
                threads.submit(() -> {
                    add(run, "late", new NewResult.NewAttempt(1, TestStatus.PASSED, null, null, null, null, null, null,
                            null, null, null), List.of());
                    accepted.add(run.id());
                });
            }
            cleaner.deleteOldRuns(now);
        }

        for (var run : all) {
            // 3 results, 8 files, a class and the run itself
            assertThat(dataOf(run)).isEqualTo(accepted.contains(run.id()) ? 13 : 0);
        }
    }

    @Test
    void zeroDaysKeepsEverything() {
        var run = fullRun(4000);

        new RunCleaner(mongo, files, runs, new ReportProperties(false, null, false, false, 0)).deleteOldRuns(now);

        assertThat(mongo.findById(run.id(), Run.class)).isNotNull();
        assertThatThrownBy(() -> new ReportProperties(false, null, false, false, -1))
                .hasMessageContaining("REPORT_RETENTION_DAYS");
    }

    @Test
    void oneRunIsDeletedOnRequest() throws Exception {
        var run = fullRun(1);
        var other = fullRun(1);
        String path = "/api/v1/suites/" + suite + "/runs/" + run.runIndex();

        assertThat(mvc.perform(delete(path)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(dataOf(run)).isPositive();
        assertThat(mvc.perform(delete(path).header("X-Api-Key", ServerTest.API_KEY)).andReturn().getResponse().getStatus())
                .isEqualTo(204);

        assertThat(dataOf(run)).isZero();
        assertThat(filesOf(other)).isEqualTo(8);
        assertThat(mvc.perform(get(path)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(delete(path).header("X-Api-Key", ServerTest.API_KEY)).andReturn().getResponse().getStatus())
                .isEqualTo(404);
    }

    @Test
    void suiteWithoutRunsIsNotListed() throws Exception {
        var run = fullRun(1);
        cleaner.delete(suite, run.runIndex());

        assertThat(mvc.perform(get("/")).andReturn().getResponse().getContentAsString()).doesNotContain(suite);
        assertThat(mvc.perform(get("/suites/" + suite)).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void onlyUnusedFilesAreDeleted() {
        var run = fullRun(1);
        var unused = file(run.id(), now.minus(Duration.ofDays(2)));
        var recent = file(run.id(), now.minus(Duration.ofHours(2)));
        var unfinishedUpload = idFrom(now.minus(Duration.ofDays(2)));
        chunk(unfinishedUpload);
        var uploadInProgress = idFrom(now);
        chunk(uploadInProgress);

        // Two days later for the files of the run, which are saved just now.
        cleaner.deleteLeftovers(now);
        cleaner.deleteLeftovers(now.plus(Duration.ofDays(2)));
        assertThat(filesOf(run)).isEqualTo(8);
        assertThat(exists(unused)).isFalse();
        assertThat(exists(recent)).isFalse();
        assertThat(chunksOf(unfinishedUpload)).isZero();
        assertThat(chunksOf(unused)).isZero();
    }

    @Test
    void newFilesAreNotLeftovers() {
        var run = start();
        var recent = file(run.id(), now.minus(Duration.ofHours(2)));
        var uploadInProgress = idFrom(now);
        chunk(uploadInProgress);

        cleaner.deleteLeftovers(now);

        assertThat(exists(recent)).isTrue();
        assertThat(chunksOf(uploadInProgress)).isEqualTo(1);
    }

    @Test
    void dataOfMissingRunsIsDeleted() {
        var run = fullRun(1);
        mongo.remove(query(where("_id").is(run.id())), Run.class);
        assertThat(dataOf(run)).isPositive();

        cleaner.deleteLeftovers(now);

        assertThat(dataOf(run)).isZero();
    }

    // --- helpers

    private Run start() {
        return runs.start(suite, new StartRun(null, null, Framework.JUNIT, null, null, null, null)).run();
    }

    /** A run with every kind of file: 5 long texts and a screenshot of a test, a report file, and the log of a class. */
    private Run fullRun(int daysAgo) {
        var run = start();
        add(run, "a", new NewResult.NewAttempt(1, TestStatus.FAILED, null, null, null, null,
                new NewResult.NewFailure(FailureKind.ERROR, "E", LONG, LONG), null, LONG, LONG, null),
                List.of(new Picture()));
        add(run, "b", new NewResult.NewAttempt(1, TestStatus.SKIPPED, null, null, null, null, null,
                new NewResult.NewSkip("later", LONG), null, null, null), List.of());
        imports.addRawReport(run.id(), "a.xml", "text/xml", "hash", new byte[10]);
        imports.addContainers(run.id(), "a.xml", "hash",
                List.of(new NewContainer("a", null, null, null, LONG, null, null)));
        var started = Date.from(now.minus(Duration.ofDays(daysAgo)));
        mongo.updateFirst(query(where("_id").is(run.id())),
                new Update().set("startedAt", started).set("lastActivityAt", started), Run.class);
        return run;
    }

    private void add(Run run, String key, NewResult.NewAttempt attempt, List<Picture> pictures) {
        results.add(suite, run.runIndex(), new NewResult(key, null, null, null, null, null, null, null, null, null,
                null, null, false, null, attempt), pictures);
    }

    private record Picture() implements ResultService.Upload {
        @Override
        public String name() {
            return "a.png";
        }

        @Override
        public String contentType() {
            return "image/png";
        }

        @Override
        public long size() {
            return 3;
        }

        @Override
        public InputStream open() {
            return new ByteArrayInputStream(new byte[3]);
        }
    }

    private static ObjectId idFrom(Instant time) {
        return new ObjectId(Date.from(time));
    }

    /** A file as GridFS saves it, with an id from the past. */
    private ObjectId file(ObjectId runId, Instant time) {
        var id = idFrom(time);
        chunk(id);
        mongo.getCollection("files.files").insertOne(new Document("_id", id).append("filename", "x").append("length", 1L)
                .append("chunkSize", 261120).append("uploadDate", Date.from(time))
                .append("metadata", new Document("runId", runId)));
        return id;
    }

    private void chunk(ObjectId fileId) {
        mongo.getCollection("files.chunks").insertOne(
                new Document("files_id", fileId).append("n", 0).append("data", new Binary(new byte[1])));
    }

    private boolean exists(ObjectId fileId) {
        return mongo.exists(query(where("_id").is(fileId)), "files.files");
    }

    private long chunksOf(ObjectId fileId) {
        return mongo.count(query(where("files_id").is(fileId)), "files.chunks");
    }

    private long filesOf(Run run) {
        return mongo.count(query(where("metadata.runId").is(run.id())), "files.files");
    }

    private long dataOf(Run run) {
        var counts = new ArrayList<Long>();
        for (String collection : List.of("test_results", "run_containers")) {
            counts.add(mongo.count(query(where("runId").is(run.id())), collection));
        }
        counts.add(mongo.count(query(where("_id").is(run.id())), "runs"));
        counts.add(filesOf(run));
        return counts.stream().mapToLong(Long::longValue).sum();
    }
}
