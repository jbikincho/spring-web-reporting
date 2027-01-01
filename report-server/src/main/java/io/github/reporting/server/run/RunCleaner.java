package io.github.reporting.server.run;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import io.github.reporting.server.ReportProperties;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Deletes runs, and data that belongs to no run any more. */
@Service
public class RunCleaner {

    private static final Logger LOG = LoggerFactory.getLogger(RunCleaner.class);

    /** Nothing that changed during this time is touched, because a run or an upload may still be in progress. */
    private static final Duration QUIET = Duration.ofDays(1);

    /** Leftovers are searched among the files of this period. It is longer than a day, in case the server was off. */
    private static final Duration CHECKED = Duration.ofDays(30);

    private static final String RESULTS = "test_results";
    private static final String CONTAINERS = "run_containers";
    private static final String FILES = "files.files";
    private static final String CHUNKS = "files.chunks";

    private final MongoTemplate mongo;
    private final FileStore files;
    private final RunService runs;
    private final ReportProperties properties;

    RunCleaner(MongoTemplate mongo, FileStore files, RunService runs, ReportProperties properties) {
        this.mongo = mongo;
        this.files = files;
        this.runs = runs;
        this.properties = properties;
    }

    /** Also runs soon after the start, because a server that is switched off every night would never reach a fixed hour. */
    @Scheduled(initialDelay = 5, fixedDelay = 24 * 60, timeUnit = TimeUnit.MINUTES)
    void daily() {
        var now = Instant.now();
        deleteOldRuns(now);
        deleteLeftovers(now);
    }

    public void delete(String suiteName, long runIndex) {
        deleteIfStill(new Criteria(), runs.get(suiteName, runIndex).id());
    }

    /**
     * Marks the run first, in one step with the check of the condition. A result that arrives before makes the run
     * active, so it is kept. A result that arrives later is refused.
     */
    boolean deleteIfStill(Criteria condition, ObjectId runId) {
        var marked = mongo.updateFirst(query(new Criteria().andOperator(where("_id").is(runId), condition)),
                new Update().set(RunService.DELETING, true), Run.class);
        if (marked.getMatchedCount() == 0) {
            return false;
        }
        delete(runId);
        return true;
    }

    /** The run goes last. If the server stops in between, the run is still there and can be deleted again. */
    private void delete(ObjectId runId) {
        mongo.remove(query(where("runId").is(runId)), TestResult.class);
        mongo.remove(query(where("runId").is(runId)), RunContainer.class);
        files.deleteAllOf(runId);
        mongo.remove(query(where("_id").is(runId)), Run.class);
    }

    int deleteOldRuns(Instant now) {
        var old = oldRuns(now);
        int deleted = 0;
        for (var id : mongo.findDistinct(query(old), "_id", Run.class, ObjectId.class)) {
            try {
                if (deleteIfStill(old, id)) {
                    deleted++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Run {} could not be deleted. The next attempt is tomorrow", id, e);
            }
        }
        if (deleted > 0) {
            LOG.info("Deleted {} runs older than {} days", deleted, properties.retentionDays());
        }
        return deleted;
    }

    /** Also runs whose deletion was interrupted. */
    Criteria oldRuns(Instant now) {
        var interrupted = where(RunService.DELETING).is(true);
        return properties.retentionDays() == 0 ? interrupted : new Criteria().orOperator(interrupted,
                where("startedAt").lt(now.minus(Duration.ofDays(properties.retentionDays())))
                        .and("lastActivityAt").lt(now.minus(QUIET)));
    }

    /** Data remains when the server stops during an upload, or when results arrive while their run is deleted. */
    void deleteLeftovers(Instant now) {
        deleteDataWithoutRun();

        var period = new Period(new ObjectId(Date.from(now.minus(CHECKED))), new ObjectId(Date.from(now.minus(QUIET))));
        var unused = unusedFiles(period);
        inParts(unused, files::delete);
        var unfinished = unfinishedUploads(period);
        inParts(unfinished, part -> mongo.getCollection(CHUNKS).deleteMany(Filters.in("files_id", part)));
        if (!unused.isEmpty() || !unfinished.isEmpty()) {
            LOG.info("Deleted {} unused files and {} unfinished uploads", unused.size(), unfinished.size());
        }
    }

    private void deleteDataWithoutRun() {
        // A run is saved before its data, so data that is found first and has no run afterwards has lost it.
        var runIds = new HashSet<ObjectId>();
        Map.of(RESULTS, "runId", CONTAINERS, "runId", FILES, "metadata.runId").forEach((collection, field) ->
                mongo.getCollection(collection).distinct(field, ObjectId.class).into(runIds));
        runIds.remove(null);
        inParts(List.copyOf(runIds), part -> mongo.getCollection("runs")
                .distinct("_id", Filters.in("_id", part), ObjectId.class).forEach(runIds::remove));
        runIds.forEach(this::delete);
        if (!runIds.isEmpty()) {
            LOG.info("Deleted the data of {} runs that do not exist", runIds.size());
        }
    }

    /** The first bytes of an id are the time when it was made. */
    private record Period(ObjectId from, ObjectId to) {
        Bson contains(String field) {
            return Filters.and(Filters.gte(field, from), Filters.lt(field, to));
        }
    }

    /** Files are saved before the result that points to them, so a server that stops in between leaves them behind. */
    private List<String> unusedFiles(Period period) {
        var byRun = new HashMap<ObjectId, List<String>>();
        mongo.getCollection(FILES).find(period.contains("_id")).projection(Projections.include("metadata.runId"))
                .forEach(file -> {
                    var metadata = file.get("metadata", Document.class);
                    if (metadata != null && metadata.get("runId") instanceof ObjectId runId) {
                        byRun.computeIfAbsent(runId, id -> new ArrayList<>()).add(file.getObjectId("_id").toHexString());
                    }
                });
        var unused = new ArrayList<String>();
        byRun.forEach((runId, ids) -> {
            var used = usedFiles(runId);
            ids.stream().filter(id -> !used.contains(id)).forEach(unused::add);
        });
        return unused;
    }

    private Set<String> usedFiles(ObjectId runId) {
        var used = new HashSet<String>();
        mongo.getCollection("runs").find(Filters.eq("_id", runId)).forEach(run -> addFileIds(run, used));
        mongo.getCollection(CONTAINERS).find(Filters.eq("runId", runId))
                .projection(Projections.exclude("stdout.text", "stderr.text", "properties"))
                .forEach(container -> addFileIds(container, used));
        mongo.getCollection(RESULTS).find(Filters.eq("runId", runId))
                .projection(Projections.exclude("attempts.stdout.text", "attempts.stderr.text",
                        "attempts.failure.message.text", "attempts.failure.stackTrace.text", "attempts.skip.details.text"))
                .forEach(result -> addFileIds(result, used));
        return used;
    }

    /** Looks at every field named "fileId", so a new kind of file is never deleted by mistake. */
    private static void addFileIds(Object value, Set<String> ids) {
        if (value instanceof Document document) {
            document.forEach((name, child) -> {
                if (name.equals("fileId") && child != null) {
                    ids.add(child.toString());
                } else {
                    addFileIds(child, ids);
                }
            });
        } else if (value instanceof Collection<?> list) {
            list.forEach(child -> addFileIds(child, ids));
        }
    }

    /** GridFS saves the content in chunks first and the file itself at the end. */
    private List<ObjectId> unfinishedUploads(Period period) {
        var ids = mongo.getCollection(CHUNKS).distinct("files_id", period.contains("files_id"), ObjectId.class)
                .into(new HashSet<>());
        mongo.getCollection(FILES).distinct("_id", period.contains("_id"), ObjectId.class).forEach(ids::remove);
        return List.copyOf(ids);
    }

    private static <T> void inParts(List<T> all, Consumer<List<T>> action) {
        for (int i = 0; i < all.size(); i += 1000) {
            action.accept(all.subList(i, Math.min(all.size(), i + 1000)));
        }
    }
}
