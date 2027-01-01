package io.github.reporting.client;

/** Plain messages on standard error. Logging frameworks may already be stopped when the last messages are written. */
final class Log {

    private Log() {
    }

    static void info(String message) {
        System.err.println("[test-report] " + message);
    }

    static void warn(String message) {
        System.err.println("[test-report] WARNING: " + message);
    }
}
