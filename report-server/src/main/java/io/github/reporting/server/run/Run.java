package io.github.reporting.server.run;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.bson.types.ObjectId;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** One execution of a suite. {@code totals} is saved when the run finishes and calculated before that. */
@Document("runs")
public record Run(
        @Id @JsonIgnore ObjectId id,
        String suiteName,
        long runIndex,
        String title,
        String externalKey,
        Framework framework,
        boolean finished,
        Outcome outcome,
        Instant startedAt,
        Instant finishedAt,
        Instant lastActivityAt,
        Long durationMs,
        String hostname,
        Integer expectedTests,
        List<NameValue> meta,
        Totals totals,
        List<Attachment> rawReports,
        List<String> warnings) {

    /** Live runs, and runs from before the import existed, have neither reports nor warnings. */
    public Run {
        rawReports = rawReports == null ? List.of() : rawReports;
        warnings = warnings == null ? List.of() : warnings;
    }

    @JsonProperty
    public String reportPath() {
        return "/suites/" + suiteName + "/runs/" + runIndex;
    }

    public Run withTotals(Totals newTotals) {
        return new Run(id, suiteName, runIndex, title, externalKey, framework, finished, outcome, startedAt,
                finishedAt, lastActivityAt, durationMs, hostname, expectedTests, meta, newTotals, rawReports, warnings);
    }
}
