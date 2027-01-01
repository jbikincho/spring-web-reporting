package io.github.reporting.server.run;

/**
 * Number of tests by status, without configuration methods.
 *
 * @param errors       the part of failed caused by an unexpected exception
 * @param flaky        the part of passed that failed in an earlier attempt
 * @param configFailed failed configuration methods, not included in total
 */
public record Totals(int total, int running, int passed, int failed, int errors, int skipped, int flaky,
        int configFailed) {

    public static final Totals NONE = new Totals(0, 0, 0, 0, 0, 0, 0, 0);

    /** A test that never reported its end counts as a failure, so such a run cannot look passed. */
    public Outcome outcome() {
        if (failed > 0 || configFailed > 0 || running > 0) {
            return Outcome.FAILED;
        }
        return total == 0 ? Outcome.EMPTY : Outcome.PASSED;
    }
}
