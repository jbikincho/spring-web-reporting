package io.github.reporting.server.run;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.bson.BsonMaximumSizeExceededException;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Saves test results. When {@link #add} returns, the result and all its files are in the database. */
@Service
public class ResultService {

    private static final int MAX_TRIES = 20;

    /**
     * Attempts up to this number keep long texts in the document. An attempt has 5 texts, so 10 attempts with 64 KB
     * each and 90 with 1 KB each need less than 4 MB. The limit depends only on the number of the attempt, so it also
     * holds when attempts are saved at the same time.
     */
    private static final int ATTEMPTS_WITH_LONG_TEXT = 10;

    private final MongoTemplate mongo;
    private final RunService runs;
    private final FileStore files;
    private final FileRules rules;

    ResultService(MongoTemplate mongo, RunService runs, FileStore files, FileRules rules) {
        this.mongo = mongo;
        this.runs = runs;
        this.files = files;
        this.rules = rules;
    }

    /** @param stored false when this attempt was already saved, so the request changed nothing */
    public record Added(String id, TestStatus status, boolean stored) {
    }

    public interface Upload {
        String name();

        String contentType();

        long size();

        InputStream open() throws IOException;
    }

    public Added add(String suiteName, long runIndex, NewResult request, List<? extends Upload> uploads) {
        var run = runs.touch(suiteName, runIndex);

        var existing = find(run.id(), request.testKey());
        if (existing != null && !accepts(existing, request.attempt())) {
            return new Added(existing.id(), existing.status(), false);
        }

        // Files first: a result never points to a file that is not saved yet.
        var savedFiles = new ArrayList<String>();
        boolean stored = false;
        try {
            var attempt = saveFiles(run.id(), request.attempt(), uploads, savedFiles);
            var added = saveResult(run.id(), request, attempt);
            stored = added.stored();
            if (stored) {
                runs.refreshIfFinished(run.id());
            }
            return added;
        } finally {
            if (!stored) {
                files.delete(savedFiles);
            }
        }
    }

    private Added saveResult(ObjectId runId, NewResult request, Attempt attempt) {
        for (int i = 1; ; i++) {
            var existing = find(runId, request.testKey());
            if (existing != null && !accepts(existing, request.attempt())) {
                return new Added(existing.id(), existing.status(), false);
            }
            try {
                var saved = mongo.save(merge(runId, existing, request, attempt));
                // The "running" state of this attempt is replaced, so nothing points to its files any more.
                files.delete(filesOf(existing, attempt.number()));
                return new Added(saved.id(), saved.status(), true);
            } catch (BsonMaximumSizeExceededException e) {
                throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                        "The description of the test is too large. Only logs and files can have any length", e);
            } catch (OptimisticLockingFailureException | DuplicateKeyException e) {
                // Another request changed the same test in between. Read it again and retry.
                if (i == MAX_TRIES) {
                    throw e;
                }
            }
        }
    }

    private TestResult find(ObjectId runId, String testKey) {
        return mongo.findOne(query(where("runId").is(runId).and("testKey").is(testKey)), TestResult.class);
    }

    /** An attempt is saved once. Only its "running" state can be replaced, and only by a final one. */
    private static boolean accepts(TestResult existing, NewResult.NewAttempt attempt) {
        return existing.attempts().stream()
                .filter(a -> a.number() == attempt.number())
                .allMatch(a -> a.status() == TestStatus.RUNNING && attempt.status() != TestStatus.RUNNING);
    }

    private static List<String> filesOf(TestResult result, int attemptNumber) {
        if (result == null) {
            return List.of();
        }
        return result.attempts().stream().filter(a -> a.number() == attemptNumber).flatMap(a -> Stream.concat(
                a.attachments().stream().map(Attachment::fileId),
                Stream.of(a.stdout(), a.stderr(),
                                a.failure() == null ? null : a.failure().message(),
                                a.failure() == null ? null : a.failure().stackTrace(),
                                a.skip() == null ? null : a.skip().details())
                        .filter(Objects::nonNull).map(LogRef::fileId).filter(Objects::nonNull)))
                .toList();
    }

    private static TestResult merge(ObjectId runId, TestResult existing, NewResult r, Attempt attempt) {
        var attempts = new ArrayList<Attempt>();
        if (existing != null) {
            existing.attempts().stream().filter(a -> a.number() != attempt.number()).forEach(attempts::add);
        }
        attempts.add(attempt);
        attempts.sort(Comparator.comparingInt(Attempt::number));

        var last = attempts.getLast();
        boolean flaky = last.status() == TestStatus.PASSED
                && attempts.stream().anyMatch(a -> a.status() == TestStatus.FAILED);
        return new TestResult(
                existing == null ? null : existing.id(),
                existing == null ? null : existing.version(),
                runId, r.testKey(), r.container(), r.className(), r.methodName(),
                firstNonNull(r.displayName(), r.methodName(), r.testKey()),
                r.signature(), r.description(), orEmpty(r.parameters()), orEmpty(r.tags()),
                orEmpty(r.dependsOnMethods()), orEmpty(r.dependsOnGroups()), r.dataProvider(), Boolean.TRUE.equals(r.configMethod()),
                last.status(), flaky, attempts.getFirst().startedAt(), last.durationMs(), RunService.now(),
                attempts, orEmpty(r.extra()));
    }

    private Attempt saveFiles(ObjectId runId, NewResult.NewAttempt a, List<? extends Upload> uploads,
            List<String> savedFiles) {
        int limit = a.number() <= ATTEMPTS_WITH_LONG_TEXT ? FileStore.INLINE_LIMIT : FileStore.SMALL_INLINE_LIMIT;
        var failure = a.failure() == null ? null : new Attempt.Failure(a.failure().kind(), a.failure().type(),
                saveLog(runId, "message.txt", a.failure().message(), limit, savedFiles),
                saveLog(runId, "stacktrace.txt", a.failure().stackTrace(), limit, savedFiles));
        var skip = a.skip() == null ? null : new Attempt.Skip(a.skip().reason(),
                saveLog(runId, "skip-details.txt", a.skip().details(), limit, savedFiles));
        var stdout = saveLog(runId, "stdout.txt", a.stdout(), limit, savedFiles);
        var stderr = saveLog(runId, "stderr.txt", a.stderr(), limit, savedFiles);

        var attachments = new ArrayList<Attachment>();
        var missing = new ArrayList<>(orEmpty(a.missingAttachments()));
        for (Upload upload : uploads) {
            String name = fileName(upload.name());
            String refusal = rules.refusal(name, upload.contentType());
            if (refusal != null) {
                missing.add(name + " (" + refusal + ")");
                continue;
            }
            try (InputStream content = upload.open()) {
                String fileId = files.save(runId, name, upload.contentType(), content);
                savedFiles.add(fileId);
                attachments.add(new Attachment(name, upload.contentType(), upload.size(), fileId));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        Instant startedAt = RunService.toMillis(a.startedAt());
        Instant finishedAt = RunService.toMillis(a.finishedAt());
        Long durationMs = a.durationMs();
        if (durationMs == null && startedAt != null && finishedAt != null) {
            durationMs = Math.max(0, Duration.between(startedAt, finishedAt).toMillis());
        }
        return new Attempt(a.number(), a.status(), a.sourceStatus(), startedAt, finishedAt, durationMs, failure, skip,
                stdout, stderr, attachments, missing);
    }

    private LogRef saveLog(ObjectId runId, String name, String text, int limit, List<String> savedFiles) {
        var log = files.saveLog(runId, name, text, limit);
        if (log != null && log.fileId() != null) {
            savedFiles.add(log.fileId());
        }
        return log;
    }

    /** Some clients send a whole path. Only its last part is kept. */
    private static String fileName(String name) {
        if (name == null || name.isBlank()) {
            return "file";
        }
        return name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
