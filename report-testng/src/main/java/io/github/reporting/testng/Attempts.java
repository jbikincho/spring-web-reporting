package io.github.reporting.testng;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.reporting.client.TestAttempt.Status;
import org.testng.ITestResult;

/**
 * Decides whether a started method is a new test, or another attempt of an earlier one.
 *
 * <p>The same method with the same parameters can run several times: in rows of a data provider, with
 * {@code invocationCount}, or as {@code @BeforeMethod} of several tests. These are separate tests and get numbers, here
 * called occurrences. Two cases are further attempts: a retry by an {@code IRetryAnalyzer}, which follows at once on the
 * same thread, and a later execution of TestNG, in which Surefire repeats failed tests.
 */
final class Attempts {

    /** One test. All fields are guarded by the lock of {@link Attempts}. */
    private static final class Entry {
        private final String key;
        private final int occurrence;
        private int attempts;
        private int execution;
        private boolean failed;

        private Entry(String key, int occurrence) {
            this.key = key;
            this.occurrence = occurrence;
        }
    }

    static final class Attempt {
        final int number;
        private final Entry entry;

        private Attempt(Entry entry, int number) {
            this.entry = entry;
            this.number = number;
        }

        String testKey() {
            return entry.occurrence == 1 ? entry.key : entry.key + "#" + entry.occurrence;
        }

        int occurrence() {
            return entry.occurrence;
        }
    }

    private static final class Retry {
        private final Entry entry;
        private final String method;
        private final Object instance;

        private Retry(Entry entry, ITestResult result) {
            this.entry = entry;
            this.method = result.getMethod().getQualifiedName();
            this.instance = result.getInstance();
        }

        private boolean matches(ITestResult result) {
            return instance == result.getInstance() && method.equals(result.getMethod().getQualifiedName());
        }
    }

    private final Map<String, List<Entry>> entries = new HashMap<>();
    private final ThreadLocal<Retry> expectedRetry = new ThreadLocal<>();
    private int execution;

    synchronized void nextExecution() {
        execution++;
    }

    synchronized Attempt start(ITestResult result, String key) {
        Entry entry = null;
        Retry retry = expectedRetry.get();
        if (result.getMethod().isTest()) {
            expectedRetry.remove();
            // The parameters are not compared: a retry asks the data provider again and can get new objects.
            if (retry != null && retry.matches(result)) {
                entry = retry.entry;
            }
        }
        if (entry == null) {
            entry = next(entries.computeIfAbsent(key, k -> new ArrayList<>()), key);
        }
        entry.execution = execution;
        entry.attempts++;
        return new Attempt(entry, entry.attempts);
    }

    /** In a repeated execution, tests that failed come first, because Surefire may repeat only those. */
    private Entry next(List<Entry> same, String key) {
        Entry next = null;
        for (Entry entry : same) {
            if (entry.execution < execution && (next == null || entry.failed && !next.failed)) {
                next = entry;
            }
        }
        if (next == null) {
            next = new Entry(key, same.size() + 1);
            same.add(next);
        }
        return next;
    }

    synchronized void finish(ITestResult result, Attempt attempt, Status status) {
        attempt.entry.failed = status == Status.FAILED;
        if (result.wasRetried()) {
            expectedRetry.set(new Retry(attempt.entry, result));
        }
    }
}
