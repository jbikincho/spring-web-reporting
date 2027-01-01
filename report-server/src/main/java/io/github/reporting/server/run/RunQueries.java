package io.github.reporting.server.run;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.bson.types.ObjectId;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Reads for the API and the report pages. */
@Service
public class RunQueries {

    /** Covers results that were being saved while the previous changes were read. */
    private static final Duration CHANGES_OVERLAP = Duration.ofSeconds(10);

    private static final Comparator<TestResult> EXECUTION_ORDER = Comparator
            .comparing(TestResult::startedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(TestResult::id);

    private final MongoTemplate mongo;
    private final TotalsCalculator totals;

    RunQueries(MongoTemplate mongo, TotalsCalculator totals) {
        this.mongo = mongo;
        this.totals = totals;
    }

    public record SuiteSummary(String name, Instant createdAt, Run latestRun) {
    }

    public record RunPage(List<Run> items, int page, int size, long totalItems) {
    }

    /** Run indexes before and after a run, or null. */
    public record Neighbours(Long previous, Long next) {
    }

    /** @param serverTime to be sent as "since" in the next request */
    public record Changes(Instant serverTime, Run run, List<TestResult> results) {
    }

    /** All conditions are optional. {@code from} is inclusive, {@code to} is exclusive. */
    public record RunFilter(Instant from, Instant to, Boolean finished, Outcome outcome) {
    }

    public List<SuiteSummary> suites() {
        return mongo.find(new Query().with(Sort.by("_id")), Suite.class).stream()
                .map(s -> new SuiteSummary(s.name(), s.createdAt(), latestRun(s.name()).orElse(null)))
                .toList();
    }

    public RunPage runs(String suiteName, RunFilter filter, int page, int size) {
        requireSuite(suiteName);
        var criteria = where("suiteName").is(suiteName);
        if (filter.from() != null || filter.to() != null) {
            var startedAt = criteria.and("startedAt");
            if (filter.from() != null) {
                startedAt.gte(filter.from());
            }
            if (filter.to() != null) {
                startedAt.lt(filter.to());
            }
        }
        if (filter.finished() != null) {
            criteria.and("finished").is(filter.finished());
        }
        if (filter.outcome() != null) {
            criteria.and("outcome").is(filter.outcome());
        }
        long count = mongo.count(query(criteria), Run.class);
        var items = mongo.find(query(criteria)
                .with(Sort.by(Sort.Direction.DESC, "startedAt", "runIndex"))
                .skip((long) page * size).limit(size), Run.class);
        return new RunPage(withTotals(items), page, size, count);
    }

    public Run run(String suiteName, long runIndex) {
        var run = mongo.findOne(query(where("suiteName").is(suiteName).and("runIndex").is(runIndex)), Run.class);
        if (run == null) {
            throw new RunNotFoundException(suiteName, runIndex);
        }
        return withTotals(List.of(run)).getFirst();
    }

    /** The run with the highest index. */
    public Optional<Run> latestRun(String suiteName) {
        var run = mongo.findOne(query(where("suiteName").is(suiteName))
                .with(Sort.by(Sort.Direction.DESC, "runIndex")), Run.class);
        return Optional.ofNullable(run).map(r -> withTotals(List.of(r)).getFirst());
    }

    /** The runs with the highest indexes, newest first. */
    public List<Run> recentRuns(String suiteName, int count) {
        return withTotals(mongo.find(query(where("suiteName").is(suiteName))
                .with(Sort.by(Sort.Direction.DESC, "runIndex")).limit(count), Run.class));
    }

    /** Indexes are not always consecutive, so the neighbours are searched for. */
    public Neighbours neighbours(Run run) {
        return new Neighbours(
                neighbour(where("suiteName").is(run.suiteName()).and("runIndex").lt(run.runIndex()),
                        Sort.Direction.DESC),
                neighbour(where("suiteName").is(run.suiteName()).and("runIndex").gt(run.runIndex()),
                        Sort.Direction.ASC));
    }

    private Long neighbour(Criteria criteria, Sort.Direction direction) {
        var run = mongo.findOne(query(criteria).with(Sort.by(direction, "runIndex")), Run.class);
        return run == null ? null : run.runIndex();
    }

    /** Results in execution order, without the text of logs and stack traces. */
    public List<TestResult> results(Run run, TestStatus status) {
        var criteria = where("runId").is(run.id());
        if (status != null) {
            criteria.and("status").is(status);
        }
        return summaries(criteria);
    }

    /** Class-level data of an imported run, in order of time. */
    public List<RunContainer> containers(Run run) {
        return mongo.find(query(where("runId").is(run.id())).with(Sort.by("startedAt", "name", "_id")), RunContainer.class);
    }

    /** One result with the text of its logs. */
    public TestResult result(Run run, String resultId) {
        var result = !ObjectId.isValid(resultId) ? null
                : mongo.findOne(query(where("_id").is(new ObjectId(resultId)).and("runId").is(run.id())),
                        TestResult.class);
        if (result == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "The run has no result " + resultId);
        }
        return result;
    }

    /** Results changed since the given time. Some may repeat from the previous call, so the caller replaces by id. */
    public Changes changes(String suiteName, long runIndex, Instant since) {
        Instant serverTime = RunService.now();
        // The run is read before the results: once it says "finished", the results are complete.
        var run = run(suiteName, runIndex);
        var criteria = where("runId").is(run.id());
        if (since != null) {
            criteria.and("updatedAt").gte(since.minus(CHANGES_OVERLAP));
        }
        return new Changes(serverTime, run, summaries(criteria));
    }

    private List<TestResult> summaries(Criteria criteria) {
        var query = query(criteria);
        query.fields().exclude("attempts.stdout.text", "attempts.stderr.text", "attempts.failure.stackTrace.text",
                "attempts.skip.details.text");
        return mongo.find(query, TestResult.class).stream().sorted(EXECUTION_ORDER).toList();
    }

    /** Totals are saved only when a run finishes, so they are calculated for the others. */
    private List<Run> withTotals(List<Run> runs) {
        var calculated = totals.calculate(runs.stream().filter(r -> r.totals() == null).map(Run::id).toList());
        return runs.stream()
                .map(r -> r.totals() != null ? r : r.withTotals(calculated.getOrDefault(r.id(), Totals.NONE)))
                .toList();
    }

    private void requireSuite(String suiteName) {
        if (!mongo.exists(query(where("_id").is(suiteName)), Suite.class)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no suite '" + suiteName + "'");
        }
    }
}
