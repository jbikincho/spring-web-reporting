package io.github.reporting.server.run;

import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * One attempt of one test. Every request carries the full description of the test, because the last one is kept.
 *
 * @param testKey      identifies the test within the run, including its parameters
 * @param parameters   values in order. A null entry is a null parameter.
 * @param configMethod true for a method such as @BeforeMethod. Missing means false.
 */
public record NewResult(
        @NotBlank String testKey,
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
        Boolean configMethod,
        List<@Valid @NotNull NameValue> extra,
        @Valid @NotNull NewAttempt attempt) {

    /** @param number starts at 1 and grows with each retry */
    public record NewAttempt(
            @Min(1) @Max(100) int number,
            @NotNull TestStatus status,
            String sourceStatus,
            Instant startedAt,
            Instant finishedAt,
            @PositiveOrZero Long durationMs,
            @Valid NewFailure failure,
            NewSkip skip,
            String stdout,
            String stderr,
            List<String> missingAttachments) {

        public NewAttempt withMissing(List<String> names) {
            return new NewAttempt(number, status, sourceStatus, startedAt, finishedAt, durationMs, failure, skip,
                    stdout, stderr, names);
        }
    }

    public NewResult withAttempt(NewAttempt other) {
        return new NewResult(testKey, container, className, methodName, displayName, signature, description,
                parameters, tags, dependsOnMethods, dependsOnGroups, dataProvider, configMethod, extra, other);
    }

    public record NewFailure(@NotNull FailureKind kind, String type, String message, String stackTrace) {
    }

    public record NewSkip(String reason, String details) {
    }
}
