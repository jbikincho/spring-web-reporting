package io.github.reporting.server.run;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.bson.types.ObjectId;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/** One test in one run. {@code status} is the status of the last attempt. */
@Document("test_results")
public record TestResult(
        @Id String id,
        @JsonIgnore @Version Long version,
        @JsonIgnore ObjectId runId,
        String testKey,
        String container,
        String className,
        String methodName,
        String displayName,
        String signature,
        String description,
        List<String> parameters,
        List<String> tags,
        List<String> dependsOnMethods,
        List<String> dependsOnGroups,
        String dataProvider,
        boolean configMethod,
        TestStatus status,
        boolean flaky,
        Instant startedAt,
        Long durationMs,
        Instant updatedAt,
        List<Attempt> attempts,
        List<NameValue> extra) {
}
