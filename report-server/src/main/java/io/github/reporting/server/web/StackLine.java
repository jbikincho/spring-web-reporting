package io.github.reporting.server.web;

import java.util.List;
import java.util.regex.Pattern;

/** One line of a stack trace. The style tells the project's own code from framework code. */
public record StackLine(String text, String style) {

    // Patterns from report-js (MIT), https://github.com/jbikincho/report-js, with JavaScript added.
    private static final Pattern FRAME = Pattern.compile("^\\s*at .*");
    private static final Pattern LIBRARY_FRAME = Pattern.compile("^\\s*at ("
            + "(java|javax|jdk|sun|com\\.sun|kotlin|org\\.junit|org\\.opentest4j|org\\.testng|org\\.assertj|org\\.hamcrest"
            + "|org\\.apache\\.maven|org\\.gradle|worker\\.org\\.gradle|org\\.springframework\\.test)\\."
            + "|.*(node_modules/|node:internal)).*");
    private static final Pattern CAUSE = Pattern.compile("^\\s*(Caused by:|Suppressed:).*");
    private static final Pattern MORE = Pattern.compile("^\\s*\\.\\.\\. \\d+ more.*");

    static List<StackLine> parse(String stackTrace) {
        return stackTrace.stripTrailing().lines().map(line -> new StackLine(line, style(line))).toList();
    }

    private static String style(String line) {
        if (MORE.matcher(line).matches() || LIBRARY_FRAME.matcher(line).matches()) {
            return "fr-lib";
        }
        if (FRAME.matcher(line).matches()) {
            return "fr-own";
        }
        return CAUSE.matcher(line).matches() ? "fr-cause" : "";
    }
}
