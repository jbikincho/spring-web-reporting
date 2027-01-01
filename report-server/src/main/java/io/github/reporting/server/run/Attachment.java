package io.github.reporting.server.run;

import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldType;

public record Attachment(String name, String contentType, long size,
        @Field(targetType = FieldType.OBJECT_ID) String fileId) {
}
