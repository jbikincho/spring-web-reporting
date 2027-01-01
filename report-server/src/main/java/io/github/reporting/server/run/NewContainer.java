package io.github.reporting.server.run;

import java.time.Instant;
import java.util.List;

/** Data of a class, a TestNG test or a whole Playwright run, which belongs to no single test. */
public record NewContainer(String name, Instant startedAt, Long durationMs, List<NameValue> properties, String stdout,
        String stderr, List<NameValue> extra) {
}
