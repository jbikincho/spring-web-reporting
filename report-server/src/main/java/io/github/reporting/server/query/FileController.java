package io.github.reporting.server.query;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

import io.github.reporting.server.run.FileStore;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class FileController {

    /** Types a browser may display. Anything else, such as SVG and HTML, can contain scripts and is downloaded. */
    private static final Set<String> INLINE_IMAGES = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");

    private final FileStore files;

    FileController(FileStore files) {
        this.files = files;
    }

    @GetMapping("/api/v1/files/{id}")
    ResponseEntity<Resource> file(@PathVariable String id) {
        var file = files.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no file " + id));

        String storedType = file.getContentType();
        boolean text = storedType.startsWith("text/plain");
        boolean inline = text || INLINE_IMAGES.contains(storedType);
        var type = text ? new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8)
                : inline ? MediaType.parseMediaType(storedType) : MediaType.APPLICATION_OCTET_STREAM;
        var disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(file.getFilename(), StandardCharsets.UTF_8).build();

        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                // A stored file never changes.
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate().immutable())
                .body(file);
    }
}
