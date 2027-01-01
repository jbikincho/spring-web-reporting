package io.github.reporting.server.run;

import jakarta.validation.constraints.NotBlank;

/** Used instead of a map, because names such as "java.version" are awkward as MongoDB field names. */
public record NameValue(@NotBlank String name, String value) {
}
