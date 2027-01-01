package io.github.reporting.server.run;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("suites")
public record Suite(@Id String name, long lastRunIndex, Instant createdAt) {
}
