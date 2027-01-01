package io.github.reporting.server.run;

import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldType;

/**
 * A text of any length. A short text is complete in {@code text}. A long one has only its beginning there, and the
 * complete text is in the file {@code fileId}. The limit is {@link FileStore#INLINE_LIMIT}.
 */
public record LogRef(String text, long sizeBytes, @Field(targetType = FieldType.OBJECT_ID) String fileId) {
}
