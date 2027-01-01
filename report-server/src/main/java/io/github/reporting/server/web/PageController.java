package io.github.reporting.server.web;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.reporting.server.SuiteName;
import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.Outcome;
import io.github.reporting.server.run.NameValue;
import io.github.reporting.server.run.Run;
import io.github.reporting.server.run.RunContainer;
import io.github.reporting.server.run.RunNotFoundException;
import io.github.reporting.server.run.RunQueries;
import io.github.reporting.server.run.TestResult;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Min;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** The web pages, and the pieces of them that the browser loads later. */
@Controller
class PageController {

    private static final int RUNS_PER_PAGE = 50;
    private static final int RUNS_IN_STRIP = 20;

    private final RunQueries queries;

    PageController(RunQueries queries) {
        this.queries = queries;
    }

    record SuiteView(String name, RunView latest, List<RunView> recent) {
    }

    record GroupView(String key, String name, String packageName, List<RowView> rows) {
    }

    /** Choices in the status filter of the run list. */
    enum Show {
        IN_PROGRESS("In progress", false, null),
        FAILED("Finished, failed", true, Outcome.FAILED),
        PASSED("Finished, passed", true, Outcome.PASSED),
        EMPTY("Finished, no tests", true, Outcome.EMPTY);

        public final String label;
        final boolean finished;
        final Outcome outcome;

        Show(String label, boolean finished, Outcome outcome) {
            this.label = label;
            this.finished = finished;
            this.outcome = outcome;
        }
    }

    @GetMapping("/")
    String suites(Model model) {
        Instant now = Instant.now();
        model.addAttribute("suites", queries.suites().stream()
                .filter(suite -> suite.latestRun() != null)
                .map(suite -> new SuiteView(suite.name(), RunView.of(suite.latestRun(), now),
                        queries.recentRuns(suite.name(), RUNS_IN_STRIP).reversed().stream()
                                .map(run -> RunView.of(run, now)).toList()))
                .toList());
        return "suites";
    }

    /** Both days are included. They are days in the reader's time zone, which the browser adds as {@code tz}. */
    @GetMapping("/suites/{suite}")
    String runs(@PathVariable @SuiteName String suite,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String tz,
            @RequestParam(required = false) Show show,
            @RequestParam(defaultValue = "0") @Min(0) int page, Model model) {
        ZoneId zone = zone(tz);
        var filter = new RunQueries.RunFilter(
                from == null ? null : from.atStartOfDay(zone).toInstant(),
                to == null ? null : to.plusDays(1).atStartOfDay(zone).toInstant(),
                show == null ? null : show.finished,
                show == null ? null : show.outcome);
        var result = queries.runs(suite, filter, page, RUNS_PER_PAGE);
        Instant now = Instant.now();

        model.addAttribute("suite", suite);
        model.addAttribute("runs", result.items().stream().map(run -> RunView.of(run, now)).toList());
        model.addAttribute("total", result.totalItems());
        model.addAttribute("page", page);
        model.addAttribute("hasNext", (page + 1L) * RUNS_PER_PAGE < result.totalItems());
        model.addAttribute("from", from);
        model.addAttribute("to", to);
        model.addAttribute("tz", tz);
        model.addAttribute("show", show);
        model.addAttribute("choices", Show.values());
        return "runs";
    }

    @GetMapping("/suites/{suite}/runs/latest")
    String latest(@PathVariable @SuiteName String suite) {
        var run = queries.latestRun(suite).orElseThrow(() -> new RunNotFoundException(suite, "latest"));
        return "redirect:" + run.reportPath();
    }

    @GetMapping("/suites/{suite}/runs/{index}")
    String report(@PathVariable @SuiteName String suite, @PathVariable long index, Model model) {
        var rows = addChanges(suite, index, null, model);
        model.addAttribute("groups", group(rows));
        return "report";
    }

    record ContainerView(String name, String duration, DetailView.LogView stdout, DetailView.LogView stderr,
            List<NameValue> properties) {

        static ContainerView of(RunContainer c) {
            var properties = new ArrayList<>(c.properties());
            properties.addAll(c.extra());
            return new ContainerView(c.name(), c.durationMs() == null ? null : Format.duration(c.durationMs()),
                    DetailView.LogView.of(c.stdout()), DetailView.LogView.of(c.stderr()), properties);
        }
    }

    /** What only imported runs have: the original files, and the data of whole classes. */
    @GetMapping("/suites/{suite}/runs/{index}/files")
    String files(@PathVariable @SuiteName String suite, @PathVariable long index, Model model) {
        var run = queries.run(suite, index);
        model.addAttribute("run", RunView.of(run, Instant.now()));
        model.addAttribute("rawReports", run.rawReports().stream()
                .map(f -> new DetailView.FileView(f.name(), f.fileId(), Format.size(f.size()), null)).toList());
        model.addAttribute("containers", queries.containers(run).stream().map(ContainerView::of).toList());
        return "files";
    }

    /** Called by the report page every 2 seconds while the run is in progress. */
    @GetMapping("/suites/{suite}/runs/{index}/updates")
    String updates(@PathVariable @SuiteName String suite, @PathVariable long index, @RequestParam Instant since,
            Model model, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("rows", addChanges(suite, index, since, model));
        return "updates";
    }

    @GetMapping("/suites/{suite}/runs/{index}/results/{resultId}/details")
    String details(@PathVariable @SuiteName String suite, @PathVariable long index, @PathVariable String resultId,
            Model model, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("detail", DetailView.of(queries.result(queries.run(suite, index), resultId)));
        return "details";
    }

    @ExceptionHandler({ResponseStatusException.class, HandlerMethodValidationException.class,
            MethodArgumentTypeMismatchException.class})
    String error(Exception e, Model model, HttpServletResponse response) {
        int status = e instanceof ErrorResponse known ? known.getStatusCode().value() : 400;
        response.setStatus(status);
        model.addAttribute("message", e instanceof ResponseStatusException known ? known.getReason()
                : "The address of this page is not valid");
        return "problem";
    }

    private List<RowView> addChanges(String suite, long index, Instant since, Model model) {
        var changes = queries.changes(suite, index, since);
        Run run = changes.run();
        model.addAttribute("since", changes.serverTime());
        model.addAttribute("run", RunView.of(run, changes.serverTime()));
        model.addAttribute("neighbours", queries.neighbours(run));
        boolean javaNames = run.framework() != Framework.PLAYWRIGHT;
        return changes.results().stream().filter(RowView::isShown).map((TestResult r) -> RowView.of(r, javaNames))
                .toList();
    }

    /** Groups with failures first, then by name. */
    private static List<GroupView> group(List<RowView> rows) {
        Map<String, GroupView> groups = new LinkedHashMap<>();
        for (var row : rows) {
            groups.computeIfAbsent(row.group(), key -> new GroupView(key, row.groupName(), row.groupPackage(),
                    new ArrayList<>())).rows().add(row);
        }
        return groups.values().stream()
                .sorted(Comparator
                        .comparing((GroupView g) -> g.rows().stream().noneMatch(r -> r.status().equals("failed")))
                        .thenComparing(GroupView::key))
                .toList();
    }

    private static ZoneId zone(String id) {
        try {
            return id == null || id.isBlank() ? ZoneId.systemDefault() : ZoneId.of(id);
        } catch (DateTimeException e) {
            return ZoneId.systemDefault();
        }
    }
}
