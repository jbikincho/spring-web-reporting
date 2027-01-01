package io.github.reporting.server.run;

import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * @param externalKey normally the CI build number. Starting again with the same key returns the same run.
 * @param startedAt   the server's time is used when missing
 */
public record StartRun(
        @Size(max = 300) String title,
        @Size(min = 1, max = 300) String externalKey,
        @NotNull Framework framework,
        Instant startedAt,
        @Size(max = 300) String hostname,
        @PositiveOrZero Integer expectedTests,
        List<@Valid @NotNull NameValue> meta) {
}
