package io.github.reporting.server.web;

import java.util.Locale;

/** Texts for people. Dates are formatted in the browser, in the reader's time zone. */
final class Format {

    private Format() {
    }

    static String plural(long count, String one) {
        return count + " " + (count == 1 ? one : one + "s");
    }

    static String duration(Long millis) {
        if (millis == null) {
            return "";
        }
        if (millis < 1000) {
            return millis + " ms";
        }
        if (millis < 59_950) {
            return String.format(Locale.ROOT, millis < 9_995 ? "%.2f s" : "%.1f s", millis / 1000.0);
        }
        long seconds = Math.round(millis / 1000.0);
        if (seconds < 3600) {
            return seconds / 60 + " min " + seconds % 60 + " s";
        }
        return seconds / 3600 + " h " + seconds % 3600 / 60 + " min";
    }

    static String size(long bytes) {
        if (bytes < 1024) {
            return plural(bytes, "byte");
        }
        if (bytes < 1024 * 1024) {
            return bytes / 1024 + " KB";
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }

    /** First line, shortened to what fits in one row. */
    static String firstLine(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String line = text.strip().lines().findFirst().orElse("");
        return line.length() <= maxLength ? line : line.substring(0, maxLength) + "…";
    }
}
