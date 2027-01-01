package io.github.reporting.server.run;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.bson.types.ObjectId;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** A saved {@link NewContainer}. Not part of the run document, which would become too large with many classes. */
@Document("run_containers")
public record RunContainer(@Id String id, @JsonIgnore ObjectId runId, String name, Instant startedAt, Long durationMs,
        List<NameValue> properties, LogRef stdout, LogRef stderr, List<NameValue> extra) {
}
