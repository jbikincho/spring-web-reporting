package io.github.reporting.server.importer;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Set;

/**
 * Reads the times of a report.
 *
 * @param zone for times without a zone. It also decides what ambiguous names such as "CST" mean.
 */
record Times(ZoneId zone) {

    /** Null if the text is missing or not a time. A report is still useful without it. */
    Instant instant(String text) {
        if (text == null) {
            return null;
        }
        try {
            // "2026-10-07T21:02:58", "...58Z", "...58+02:00" and, from TestNG, "...58 CET"
            var format = new DateTimeFormatterBuilder().append(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    .optionalStart().appendLiteral(' ').optionalEnd()
                    .optionalStart().appendOffsetId().optionalEnd()
                    .optionalStart().appendZoneText(TextStyle.SHORT, Set.of(zone)).optionalEnd()
                    .toFormatter(Locale.ENGLISH);
            var time = format.parseBest(text.strip(), ZonedDateTime::from, LocalDateTime::from);
            return time instanceof ZonedDateTime zoned ? zoned.toInstant()
                    : ((LocalDateTime) time).atZone(zone).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** "1,234.5" seconds in milliseconds, or null. */
    static Long seconds(String text) {
        try {
            return text == null ? null : Math.max(0, Math.round(Double.parseDouble(text.replace(",", "")) * 1000));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Long millis(String text) {
        try {
            return text == null ? null : Math.max(0, Long.parseLong(text));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Instant end(Instant start, Long durationMs) {
        return start == null || durationMs == null ? null : start.plus(Duration.ofMillis(durationMs));
    }
}
