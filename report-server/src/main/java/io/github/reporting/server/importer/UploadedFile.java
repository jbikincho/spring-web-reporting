package io.github.reporting.server.importer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

import io.github.reporting.server.run.ResultService;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;

/**
 * A file of an import. Its content is read only when it is needed.
 *
 * @param name     with its folders, if the upload had them
 * @param required whether the user sent it as a report, so it is a problem if it is not one
 */
record UploadedFile(String name, String contentType, long size, Content content, boolean required)
        implements ResultService.Upload {

    interface Content {
        InputStream open() throws IOException;
    }

    UploadedFile {
        name = name.replace('\\', '/');
        if (contentType == null || contentType.equals(MediaType.APPLICATION_OCTET_STREAM_VALUE)) {
            contentType = MediaTypeFactory.getMediaType(name).orElse(MediaType.APPLICATION_OCTET_STREAM).toString();
        }
    }

    UploadedFile(String name, String contentType, byte[] content) {
        this(name == null ? "file" : name, contentType, content.length, () -> new ByteArrayInputStream(content), false);
    }

    String baseName() {
        return name.substring(name.lastIndexOf('/') + 1);
    }

    @Override
    public InputStream open() throws IOException {
        return content.open();
    }
}
