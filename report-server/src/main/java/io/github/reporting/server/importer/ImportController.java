package io.github.reporting.server.importer;

import java.io.IOException;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import javax.xml.stream.XMLStreamException;

import io.github.reporting.server.SuiteName;
import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.Run;
import io.github.reporting.server.run.StartRun;
import jakarta.validation.Validator;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

/** Receives report files after the tests have run. */
@RestController
class ImportController {

    private final ImportService imports;
    private final Validator validator;
    private final long maxFileSize;

    ImportController(ImportService imports, Validator validator, MultipartProperties limits) {
        this.imports = imports;
        this.validator = validator;
        this.maxFileSize = limits.getMaxFileSize().toBytes();
    }

    /**
     * @param results     report files, or ZIP files with reports and screenshots
     * @param attachments screenshots and other files, also as ZIP
     * @param timezone    for times without a zone. The server's zone is used when missing.
     * @param startedAt   for reports without times
     */
    @PostMapping(path = "/api/v1/suites/{suite}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Run> add(@PathVariable @SuiteName String suite,
            @RequestParam List<MultipartFile> results,
            @RequestParam(required = false) List<MultipartFile> attachments,
            @RequestParam(required = false) String title,
            @RequestParam(required = false) String externalKey,
            @RequestParam(required = false) String timezone,
            @RequestParam(required = false) Instant startedAt,
            @RequestParam(defaultValue = "true") boolean finish,
            MultipartHttpServletRequest request) throws IOException, XMLStreamException {
        // Read from the request, because Spring would split a value at its commas.
        var meta = new ArrayList<NameValue>();
        String[] values = request.getParameterValues("meta");
        for (String value : values == null ? new String[0] : values) {
            int equals = value.indexOf('=');
            if (equals < 1) {
                throw badRequest("meta needs the form name=value, but was '" + value + "'");
            }
            meta.add(new NameValue(value.substring(0, equals).strip(), value.substring(equals + 1).strip()));
        }
        var start = new StartRun(title, externalKey, Framework.OTHER, startedAt, null, null, meta);
        validator.validate(start).stream().findFirst().ifPresent(v -> {
            throw badRequest(v.getPropertyPath() + " " + v.getMessage());
        });

        try (var files = new UploadedFiles(maxFileSize)) {
            for (var file : results) {
                files.add(file, true);
            }
            for (var file : attachments == null ? List.<MultipartFile>of() : attachments) {
                files.add(file, false);
            }
            var run = imports.add(suite, files, new ImportService.Options(start, zone(timezone), finish));
            return ResponseEntity.status(HttpStatus.CREATED)
                    .location(URI.create("/api/v1/suites/" + suite + "/runs/" + run.runIndex())).body(run);
        }
    }

    private static ZoneId zone(String id) {
        try {
            return id == null || id.isBlank() ? ZoneId.systemDefault() : ZoneId.of(id.strip());
        } catch (DateTimeException e) {
            throw badRequest("'" + id + "' is not a time zone, for example Europe/Warsaw");
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
