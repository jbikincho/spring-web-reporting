package io.github.reporting.server.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.reporting.server.ServerTest;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Totals of a finished run, when results are still being saved. */
@ServerTest
class RunTotalsIT {

    @Autowired
    RunService runs;

    @Autowired
    MongoTemplate mongo;

    /** One thread per task. Java's shared pool can be smaller than the number of writers, which never end by themselves. */
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final String suite = "suite-" + UUID.randomUUID();

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    /** The API refuses results after the end, so they are written directly to keep the totals changing all the time. */
    @Test
    void requestsEndWhileResultsKeepArriving() throws Exception {
        var run = runs.start(suite, new StartRun(null, null, Framework.JUNIT, null, null, null, null)).run();
        var stop = new AtomicBoolean();
        var saved = new AtomicInteger();
        var writers = List.of(1, 2, 3).stream().map(w -> CompletableFuture.runAsync(() -> {
            while (!stop.get()) {
                insertPassed(run.id());
                saved.incrementAndGet();
            }
        }, threads)).toList();
        try {
            CompletableFuture.runAsync(() -> runs.finish(suite, run.runIndex(), null), threads).get(10, TimeUnit.SECONDS);
            var requests = List.of(1, 2, 3, 4).stream().map(r -> CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 25; i++) {
                    runs.refreshIfFinished(run.id());
                }
            }, threads)).toArray(CompletableFuture[]::new);
            CompletableFuture.allOf(requests).get(20, TimeUnit.SECONDS);
        } finally {
            stop.set(true);
            CompletableFuture.allOf(writers.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
        }

        runs.refreshIfFinished(run.id());

        assertThat(mongo.findById(run.id(), Run.class).totals().passed()).isEqualTo(saved.get()).isPositive();
    }

    private void insertPassed(ObjectId runId) {
        mongo.getCollection("test_results").insertOne(new Document("runId", runId)
                .append("testKey", UUID.randomUUID().toString()).append("status", "PASSED")
                .append("configMethod", false).append("flaky", false).append("attempts", List.of()));
    }
}
