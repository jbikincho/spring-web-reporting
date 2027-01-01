package io.github.reporting.server.run;

import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldType;

/**
 * A text of any length. Up to {@link FileStore#INLINE_LIMIT} bytes, {@code text} is complete. Above that it holds
 * the beginning, and the complete text is in the file {@code fileId}.
 */
public record LogRef(String text, long sizeBytes, @Field(targetType = FieldType.OBJECT_ID) String fileId) {
}
