package io.github.reporting.server.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.Run;
import io.github.reporting.server.run.Totals;
import org.junit.jupiter.api.Test;

class FormatTest {

    private static final Instant NOW = Instant.parse("2026-10-07T19:04:00Z");

    @Test
    void durations() {
        assertThat(List.of(7L, 7455L, 9999L, 43_500L, 59_960L, 97_056L, 3_600_000L, 5_430_000L).stream()
                .map(Format::duration)).containsExactly("7 ms", "7.46 s", "10.0 s", "43.5 s", "1 min 0 s",
                        "1 min 37 s", "1 h 0 min", "1 h 30 min");
    }

    @Test
    void verdictsOfFinishedRuns() {
        assertThat(verdict(new Totals(20, 0, 12, 4, 1, 4, 1, 0))).isEqualTo("4 tests failed");
        assertThat(verdict(new Totals(1, 0, 0, 1, 0, 0, 0, 0))).isEqualTo("1 test failed");
        assertThat(verdict(new Totals(3, 0, 3, 0, 0, 0, 0, 0))).isEqualTo("All 3 tests passed");
        assertThat(verdict(new Totals(3, 0, 2, 0, 0, 1, 0, 0))).isEqualTo("All 2 executed tests passed");
        assertThat(verdict(new Totals(2, 0, 0, 0, 0, 2, 0, 0))).isEqualTo("2 tests skipped, none run");
        assertThat(verdict(new Totals(2, 1, 1, 0, 0, 0, 0, 0))).isEqualTo("1 test did not finish");
        assertThat(verdict(new Totals(2, 0, 2, 0, 0, 0, 0, 1))).isEqualTo("1 configuration method failed");
        assertThat(verdict(Totals.NONE)).isEqualTo("No tests were run");
    }

    @Test
    void passRateIsOnlyFullWhenEverythingPassed() {
        assertThat(view(new Totals(5000, 0, 4999, 1, 0, 0, 0, 0), true).summary()).contains("Pass rate 99.9%");
        assertThat(view(new Totals(20, 0, 12, 4, 1, 4, 1, 0), true).summary()).isEqualTo("20 tests, run in 1 min 37 s. "
                + "Pass rate 75% of executed tests. 1 failure was an unexpected exception. "
                + "1 test passed only after a retry.");
    }

    @Test
    void stackTraceShowsOwnCode() {
        assertThat(StackLine.parse("""
                java.lang.AssertionError: no
                \tat org.junit.jupiter.api.Assertions.fail(Assertions.java:1)
                \tat java.base/java.lang.reflect.Method.invoke(Method.java:580)
                \tat com.acme.LoginTest.login(LoginTest.java:7)
                Caused by: java.io.IOException
                \t... 12 more
                    at tests/login.spec.ts:12:3
                    at node:internal/process:1:1
                """).stream().map(StackLine::style)).containsExactly("", "fr-lib", "fr-lib", "fr-own", "fr-cause",
                        "fr-lib", "fr-own", "fr-lib");
    }

    private static String verdict(Totals totals) {
        return view(totals, true).verdict();
    }

    private static RunView view(Totals totals, boolean finished) {
        return RunView.of(new Run(null, "checkout-ui", 1, null, null, Framework.JUNIT, finished,
                finished ? totals.outcome() : null, NOW, NOW, NOW, 97_056L, null, null, List.of(), totals, null, null), NOW);
    }
}
