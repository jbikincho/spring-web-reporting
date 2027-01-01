package io.github.reporting.server.importer;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.reporting.server.run.FailureKind;
import io.github.reporting.server.run.NameValue;

/** Small rules for texts that all report formats share. */
final class Texts {

    private static final Pattern TERMINAL_COLOURS = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern ASSERTION = Pattern.compile("Assert|ComparisonFailure|MultipleFailures");

    private Texts() {
    }

    static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }

    static String strip(String text) {
        return text == null ? null : text.strip();
    }

    static String withoutColours(String text) {
        return text == null ? null : TERMINAL_COLOURS.matcher(text).replaceAll("");
    }

    static String firstLine(String text) {
        return text == null ? null : text.lines().findFirst().orElse("");
    }

    /** "org.acme.SomeException: No connection" becomes "No connection", when the type is known. */
    static String withoutType(String message, String type) {
        if (message == null || type == null || !message.startsWith(type)) {
            return message;
        }
        String rest = message.substring(type.length());
        return rest.isBlank() ? null : rest.startsWith(":") ? rest.substring(1).strip() : message;
    }

    static FailureKind kindOf(String exceptionType) {
        return exceptionType != null && ASSERTION.matcher(exceptionType).find() ? FailureKind.ASSERTION
                : FailureKind.ERROR;
    }

    /** Attributes that the parser does not know, for example from a newer version of the framework. */
    static List<NameValue> unknown(Map<String, String> attributes, Set<String> known) {
        return attributes.entrySet().stream().filter(a -> !known.contains(a.getKey()) && !a.getValue().isBlank())
                .map(a -> new NameValue(a.getKey(), a.getValue())).toList();
    }
}
