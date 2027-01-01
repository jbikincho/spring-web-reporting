package io.github.reporting.server.query;

import java.time.Instant;
import java.util.List;

import io.github.reporting.server.SuiteName;
import io.github.reporting.server.run.Outcome;
import io.github.reporting.server.run.Run;
import io.github.reporting.server.run.RunNotFoundException;
import io.github.reporting.server.run.RunContainer;
import io.github.reporting.server.run.RunQueries;
import io.github.reporting.server.run.TestResult;
import io.github.reporting.server.run.TestStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/suites")
class QueryController {

    private final RunQueries queries;

    QueryController(RunQueries queries) {
        this.queries = queries;
    }

    @GetMapping
    List<RunQueries.SuiteSummary> suites() {
        return queries.suites();
    }

    /** Newest first. Times are ISO 8601, for example 2026-10-07T00:00:00Z. */
    @GetMapping("/{suite}/runs")
    RunQueries.RunPage runs(@PathVariable @SuiteName String suite,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) Boolean finished,
            @RequestParam(required = false) Outcome outcome,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size) {
        return queries.runs(suite, new RunQueries.RunFilter(from, to, finished, outcome), page, size);
    }

    @GetMapping("/{suite}/runs/latest")
    Run latest(@PathVariable @SuiteName String suite) {
        return queries.latestRun(suite).orElseThrow(() -> new RunNotFoundException(suite, "latest"));
    }

    @GetMapping("/{suite}/runs/{index}")
    Run run(@PathVariable @SuiteName String suite, @PathVariable long index) {
        return queries.run(suite, index);
    }

    @GetMapping("/{suite}/runs/{index}/results")
    List<TestResult> results(@PathVariable @SuiteName String suite, @PathVariable long index,
            @RequestParam(required = false) TestStatus status) {
        return queries.results(queries.run(suite, index), status);
    }

    /** Class-level data, which only imported runs have. */
    @GetMapping("/{suite}/runs/{index}/containers")
    List<RunContainer> containers(@PathVariable @SuiteName String suite, @PathVariable long index) {
        return queries.containers(queries.run(suite, index));
    }

    @GetMapping("/{suite}/runs/{index}/results/{resultId}")
    TestResult result(@PathVariable @SuiteName String suite, @PathVariable long index,
            @PathVariable String resultId) {
        return queries.result(queries.run(suite, index), resultId);
    }

    @GetMapping("/{suite}/runs/{index}/changes")
    RunQueries.Changes changes(@PathVariable @SuiteName String suite, @PathVariable long index,
            @RequestParam(required = false) Instant since) {
        return queries.changes(suite, index, since);
    }
}
