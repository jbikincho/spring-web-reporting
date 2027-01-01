package io.github.reporting.server.run;

import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldType;

/** An imported report file. The name and the hash of the content tell whether it was imported before. */
public record RawReport(String name, String contentType, long size,
        @Field(targetType = FieldType.OBJECT_ID) String fileId, String sha256) {
}
