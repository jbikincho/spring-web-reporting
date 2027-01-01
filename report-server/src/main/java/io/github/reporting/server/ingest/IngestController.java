package io.github.reporting.server.ingest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.List;

import io.github.reporting.server.SuiteName;
import io.github.reporting.server.run.NewResult;
import io.github.reporting.server.run.ResultService;
import io.github.reporting.server.run.Run;
import io.github.reporting.server.run.RunCleaner;
import io.github.reporting.server.run.RunService;
import io.github.reporting.server.run.StartRun;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Receives results while the tests run. */
@RestController
@RequestMapping("/api/v1/suites/{suite}/runs")
class IngestController {

    private final RunService runs;
    private final ResultService results;
    private final RunCleaner cleaner;

    IngestController(RunService runs, ResultService results, RunCleaner cleaner) {
        this.runs = runs;
        this.results = results;
        this.cleaner = cleaner;
    }

    /** 201 for a new run, 200 when the run with this externalKey already exists. */
    @PostMapping
    ResponseEntity<Run> start(@PathVariable @SuiteName String suite, @Valid @RequestBody StartRun request) {
        var started = runs.start(suite, request);
        var location = URI.create("/api/v1/suites/" + suite + "/runs/" + started.run().runIndex());
        return ResponseEntity.status(started.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .location(location)
                .body(started.run());
    }

    @PostMapping(path = "/{index}/results", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResultService.Added addResult(@PathVariable @SuiteName String suite, @PathVariable long index,
            @Valid @RequestBody NewResult result) {
        return results.add(suite, index, result, List.of());
    }

    @PostMapping(path = "/{index}/results", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResultService.Added addResultWithFiles(@PathVariable @SuiteName String suite, @PathVariable long index,
            @Valid @RequestPart NewResult result, @RequestPart(required = false) List<MultipartFile> files) {
        var uploads = files == null ? List.<MultipartUpload>of() : files.stream().map(MultipartUpload::new).toList();
        return results.add(suite, index, result, uploads);
    }

    @PostMapping("/{index}/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void heartbeat(@PathVariable @SuiteName String suite, @PathVariable long index) {
        runs.touch(suite, index);
    }

    @PostMapping("/{index}/finish")
    Run finish(@PathVariable @SuiteName String suite, @PathVariable long index,
            @RequestBody(required = false) FinishRun request) {
        return runs.finish(suite, index, request == null ? null : request.finishedAt());
    }

    /** For CI jobs that share one run between several processes and know only its key. */
    @PostMapping("/finish")
    Run finishByKey(@PathVariable @SuiteName String suite, @RequestParam String externalKey) {
        return runs.finish(suite, runs.indexOf(suite, externalKey), null);
    }

    /** Deletes the run with its results and files. Its index is not used again. */
    @DeleteMapping("/{index}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable @SuiteName String suite, @PathVariable long index) {
        cleaner.delete(suite, index);
    }

    /** @param finishedAt the server's time is used when missing */
    record FinishRun(Instant finishedAt) {
    }

    private record MultipartUpload(MultipartFile file) implements ResultService.Upload {

        @Override
        public String name() {
            return file.getOriginalFilename();
        }

        @Override
        public String contentType() {
            return file.getContentType() == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : file.getContentType();
        }

        @Override
        public long size() {
            return file.getSize();
        }

        @Override
        public InputStream open() throws IOException {
            return file.getInputStream();
        }
    }
}
