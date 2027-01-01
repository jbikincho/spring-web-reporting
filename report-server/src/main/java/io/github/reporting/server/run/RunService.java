package io.github.reporting.server.run;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/** Starts, keeps alive and finishes runs. */
@Service
public class RunService {

    private static final FindAndModifyOptions RETURN_NEW = FindAndModifyOptions.options().returnNew(true);

    /** Exists only in the database, to order the updates of the totals. */
    private static final String TOTALS_VERSION = "totalsVersion";

    /** Exists only in the database, while a run is being deleted. */
    static final String DELETING = "deleting";

    private final MongoTemplate mongo;
    private final TotalsCalculator totals;

    RunService(MongoTemplate mongo, TotalsCalculator totals) {
        this.mongo = mongo;
        this.totals = totals;
    }

    public record Started(Run run, boolean created) {
    }

    public Started start(String suiteName, StartRun request) {
        var existing = findByExternalKey(suiteName, request.externalKey());
        if (existing.isPresent()) {
            return new Started(existing.get(), false);
        }
        Instant now = now();
        Instant startedAt = request.startedAt() == null ? now : toMillis(request.startedAt());
        var run = new Run(new ObjectId(), suiteName, nextIndex(suiteName, now), request.title(), request.externalKey(),
                request.framework(), false, null, startedAt, null, now, null, request.hostname(),
                request.expectedTests(), request.meta() == null ? List.of() : request.meta(), null, null, null);
        try {
            return new Started(mongo.insert(run).withTotals(Totals.NONE), true);
        } catch (DuplicateKeyException e) {
            // Another process started the run with the same key a moment ago. Its run is used, our index is skipped.
            return findByExternalKey(suiteName, request.externalKey())
                    .map(other -> new Started(other, false))
                    .orElseThrow(() -> e);
        }
    }

    /** Records that the test process is still working. Returns the run, or fails if it is missing or finished. */
    public Run touch(String suiteName, long runIndex) {
        var run = mongo.findAndModify(query(byIndex(suiteName, runIndex).and("finished").is(false).and(DELETING).ne(true)),
                new Update().set("lastActivityAt", now()), RETURN_NEW, Run.class);
        if (run == null) {
            var refused = get(suiteName, runIndex);
            if (!refused.finished()) {
                throw new RunNotFoundException(suiteName, runIndex); // it is being deleted
            }
            throw new RunFinishedException(refused);
        }
        return run;
    }

    public long indexOf(String suiteName, String externalKey) {
        return findByExternalKey(suiteName, externalKey).map(Run::runIndex)
                .orElseThrow(() -> new RunNotFoundException(suiteName, "with the key '" + externalKey + "'"));
    }

    /** Sets the finished flag together with the outcome and totals. Repeating it changes nothing. */
    public Run finish(String suiteName, long runIndex, Instant finishedAt) {
        var run = get(suiteName, runIndex);
        if (!run.finished()) {
            Instant end = finishedAt == null ? now() : toMillis(finishedAt);
            var current = totals.calculate(run.id());
            mongo.updateFirst(query(where("_id").is(run.id()).and("finished").is(false)),
                    new Update()
                            .set("finished", true)
                            .set("finishedAt", end)
                            .set("lastActivityAt", now())
                            .set("durationMs", Math.max(0, Duration.between(run.startedAt(), end).toMillis()))
                            .set("totals", current)
                            .set("outcome", current.outcome()),
                    Run.class);
        }
        refreshIfFinished(run.id());
        return get(suiteName, runIndex);
    }

    /**
     * Includes results that were being saved at the moment the run was finished. Several requests can do this at once.
     * Each one takes a number before it counts, and saves its totals only if nobody took a later number. The request
     * with the last number counts after all others have saved their results, so its totals are complete, and no request
     * has to repeat anything.
     */
    void refreshIfFinished(ObjectId runId) {
        var run = mongo.findAndModify(query(where("_id").is(runId).and("finished").is(true)),
                new Update().inc(TOTALS_VERSION, 1), RETURN_NEW, Document.class, mongo.getCollectionName(Run.class));
        if (run == null) {
            return;
        }
        var current = totals.calculate(runId);
        mongo.updateFirst(query(where("_id").is(runId).and(TOTALS_VERSION).is(run.get(TOTALS_VERSION))),
                new Update().set("totals", current).set("outcome", current.outcome()), Run.class);
    }

    Run get(String suiteName, long runIndex) {
        var run = mongo.findOne(query(byIndex(suiteName, runIndex)), Run.class);
        if (run == null) {
            throw new RunNotFoundException(suiteName, runIndex);
        }
        return run;
    }

    private Optional<Run> findByExternalKey(String suiteName, String externalKey) {
        if (externalKey == null) {
            return Optional.empty();
        }
        var run = mongo.findOne(query(where("suiteName").is(suiteName).and("externalKey").is(externalKey)), Run.class);
        return Optional.ofNullable(run)
                .map(r -> r.totals() != null ? r : r.withTotals(totals.calculate(r.id())));
    }

    /** One atomic operation, so runs started at the same time never get the same number. */
    private long nextIndex(String suiteName, Instant now) {
        Query suite = query(where("_id").is(suiteName));
        Update increment = new Update().inc("lastRunIndex", 1).setOnInsert("createdAt", now);
        var options = FindAndModifyOptions.options().returnNew(true).upsert(true);
        try {
            return mongo.findAndModify(suite, increment, options, Suite.class).lastRunIndex();
        } catch (DuplicateKeyException e) {
            // Two first runs created the suite at once. It exists now, so the second try only increments.
            return mongo.findAndModify(suite, increment, options, Suite.class).lastRunIndex();
        }
    }

    private static Criteria byIndex(String suiteName, long runIndex) {
        return where("suiteName").is(suiteName).and("runIndex").is(runIndex);
    }

    static Instant now() {
        return toMillis(Instant.now());
    }

    /** MongoDB dates have millisecond precision. */
    static Instant toMillis(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.MILLIS);
    }
}
