package io.github.reporting.server.web;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.Outcome;
import io.github.reporting.server.run.Run;
import io.github.reporting.server.run.Totals;

/**
 * What the pages say about a run.
 *
 * @param style         "failed", "passed", "running" or "empty"
 * @param inactiveSince set when a run in progress stopped sending anything
 */
public record RunView(
        String suiteName,
        long index,
        String title,
        boolean finished,
        String status,
        String style,
        String verdict,
        String summary,
        Instant startedAt,
        String duration,
        String hostname,
        List<NameValue> meta,
        Totals totals,
        Integer progressPercent,
        Instant inactiveSince,
        List<String> warnings,
        boolean imported) {

    private static final Duration INACTIVE_AFTER = Duration.ofMinutes(5);

    static RunView of(Run run, Instant now) {
        boolean inactive = !run.finished() && run.lastActivityAt().isBefore(now.minus(INACTIVE_AFTER));
        long elapsed = run.finished() ? run.durationMs()
                : Math.max(0, Duration.between(run.startedAt(), inactive ? run.lastActivityAt() : now).toMillis());
        String duration = Format.duration(elapsed);
        return new RunView(run.suiteName(), run.runIndex(), run.title() == null ? run.suiteName() : run.title(),
                run.finished(), run.finished() ? "Finished" : "In progress", style(run),
                run.finished() ? finishedVerdict(run.totals()) : progressVerdict(run.totals()),
                summary(run, duration), run.startedAt(), duration, run.hostname(), run.meta(), run.totals(),
                progress(run), inactive ? run.lastActivityAt() : null, run.warnings(), !run.rawReports().isEmpty());
    }

    private static String style(Run run) {
        var totals = run.totals();
        if (run.finished()) {
            return run.outcome() == Outcome.FAILED ? "failed" : run.outcome() == Outcome.PASSED ? "passed" : "empty";
        }
        return totals.failed() + totals.configFailed() > 0 ? "failed" : "running";
    }

    private static String finishedVerdict(Totals t) {
        if (t.failed() > 0) {
            return Format.plural(t.failed(), "test") + " failed";
        }
        if (t.configFailed() > 0) {
            return Format.plural(t.configFailed(), "configuration method") + " failed";
        }
        if (t.running() > 0) {
            return Format.plural(t.running(), "test") + " did not finish";
        }
        if (t.total() == 0) {
            return "No tests were run";
        }
        if (t.passed() == 0) {
            return Format.plural(t.skipped(), "test") + " skipped, none run";
        }
        if (t.passed() == 1) {
            return "1 test passed";
        }
        return "All " + t.passed() + (t.skipped() > 0 ? " executed" : "") + " tests passed";
    }

    private static String progressVerdict(Totals t) {
        if (t.failed() > 0) {
            return Format.plural(t.failed(), "test") + " failed so far";
        }
        if (t.configFailed() > 0) {
            return Format.plural(t.configFailed(), "configuration method") + " failed so far";
        }
        return t.total() == t.running() ? "Waiting for the first result" : "No failures so far";
    }

    private static String summary(Run run, String duration) {
        var t = run.totals();
        int done = t.total() - t.running();
        var text = new StringBuilder();
        if (run.finished()) {
            text.append(Format.plural(t.total(), "test")).append(", run in ").append(duration).append('.');
        } else if (run.expectedTests() != null && run.expectedTests() >= t.total()) {
            text.append(done).append(" of ").append(Format.plural(run.expectedTests(), "test")).append(" done.");
        } else {
            text.append(Format.plural(done, "test")).append(" done.");
        }
        int executed = t.passed() + t.failed();
        if (executed > 0) {
            text.append(" Pass rate ").append(percent(t.passed(), executed)).append("% of executed tests.");
        }
        if (t.errors() > 0) {
            text.append(' ').append(t.errors()).append(t.errors() == 1 ? " failure was an unexpected exception."
                    : " failures were unexpected exceptions.");
        }
        if (t.flaky() > 0) {
            text.append(' ').append(Format.plural(t.flaky(), "test")).append(" passed only after a retry.");
        }
        return text.toString();
    }

    /** Rounded down, so 100% always means that everything passed. */
    private static String percent(int part, int all) {
        return BigDecimal.valueOf(part * 100L).divide(BigDecimal.valueOf(all), 1, RoundingMode.DOWN)
                .stripTrailingZeros().toPlainString();
    }

    private static Integer progress(Run run) {
        var t = run.totals();
        if (run.finished() || run.expectedTests() == null || run.expectedTests() == 0
                || run.expectedTests() < t.total()) {
            return null;
        }
        return (t.total() - t.running()) * 100 / run.expectedTests();
    }
}
