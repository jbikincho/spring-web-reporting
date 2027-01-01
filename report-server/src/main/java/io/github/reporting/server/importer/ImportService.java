package io.github.reporting.server.importer;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipException;

import javax.xml.stream.XMLStreamException;

import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.ImportStore;
import io.github.reporting.server.run.NewContainer;
import io.github.reporting.server.run.NewResult;
import io.github.reporting.server.run.ResultService;
import io.github.reporting.server.run.Run;
import io.github.reporting.server.run.RunFinishedException;
import io.github.reporting.server.run.RunService;
import io.github.reporting.server.run.StartRun;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Saves uploaded report files as a run, through the same services as the live results. */
@Service
class ImportService {

    private final RunService runs;
    private final ResultService results;
    private final ImportStore store;
    private final JsonMapper json;

    ImportService(RunService runs, ResultService results, ImportStore store, JsonMapper json) {
        this.runs = runs;
        this.results = results;
        this.store = store;
        this.json = json;
    }

    /**
     * @param run    title, details and key of the run. Its framework and start time are used only if they are set.
     * @param finish false when other imports for the same key will follow
     */
    record Options(StartRun run, ZoneId zone, boolean finish) {
    }

    /** A file that looks like a report. One of the two contents is set. */
    private record Source(UploadedFile file, byte[] bytes, XmlElement xml, tools.jackson.databind.JsonNode json) {
    }

    Run add(String suite, UploadedFiles upload, Options options) throws IOException {
        var warnings = new ArrayList<>(upload.warnings());
        var sources = readSources(upload.files(), warnings);
        var reports = parse(sources, options.zone());
        if (reports.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No test report was found in the upload"
                    + (warnings.isEmpty() ? "" : ". " + String.join(". ", warnings)));
        }

        var period = Period.of(reports);
        var wanted = options.run();
        var started = runs.start(suite, new StartRun(wanted.title(), wanted.externalKey(), framework(reports),
                wanted.startedAt() == null ? period.start() : wanted.startedAt(),
                reports.stream().map(Report::hostname).filter(Objects::nonNull).findFirst().orElse(null),
                null, wanted.meta()));
        var run = started.run();
        if (run.finished()) {
            throw new RunFinishedException(run);
        }

        for (var source : sources) {
            store.addRawReport(run.id(), source.file().name(), source.file().contentType(), source.bytes());
        }
        for (var report : reports) {
            store.addContainers(run.id(), report.containers());
        }
        var reportFiles = new HashSet<>(sources.stream().map(Source::file).toList());
        var matcher = new FileMatcher(upload.files().stream().filter(f -> !reportFiles.contains(f)).toList());
        addResults(run, reports, matcher, warnings);
        store.addWarnings(run.id(), warnings);
        return options.finish() ? runs.finish(suite, run.runIndex(), period.end()) : runs.touch(suite, run.runIndex());
    }

    // --- reading

    private List<Source> readSources(List<UploadedFile> files, List<String> warnings) throws IOException {
        var sources = new ArrayList<Source>();
        for (var file : files) {
            String name = file.name().toLowerCase();
            boolean xml = name.endsWith(".xml");
            if (!xml && !name.endsWith(".json")) {
                if (file.required()) {
                    warnings.add(file.name() + " is not a report: only XML, JSON and ZIP files can be imported");
                }
                continue;
            }
            try {
                byte[] bytes;
                try (var in = file.open()) {
                    bytes = in.readAllBytes();
                }
                var source = xml ? new Source(file, bytes, XmlElement.parse(new ByteArrayInputStream(bytes)), null)
                        : new Source(file, bytes, null, json.readTree(bytes));
                if (isReport(source)) {
                    sources.add(source);
                } else if (!xml && source.json().isMissingNode()) {
                    warnings.add(file.name() + " could not be read: The file is empty");
                } else if (file.required()) {
                    warnings.add(file.name() + " is not a JUnit, TestNG or Playwright report");
                }
            } catch (XMLStreamException | JacksonException | ZipException | EOFException e) {
                warnings.add(file.name() + " could not be read: " + Texts.firstLine(e.getMessage()));
            }
        }
        return sources;
    }

    private static boolean isReport(Source source) {
        return source.xml() != null ? JUnitXmlParser.accepts(source.xml()) || TestNgXmlParser.accepts(source.xml())
                : source.json() != null && PlaywrightJsonParser.accepts(source.json());
    }

    private static List<Report> parse(List<Source> sources, ZoneId zone) {
        var times = new Times(zone);
        var keys = new Report.Keys();
        Set<String> testNgClasses = new HashSet<>();
        sources.stream().map(Source::xml).filter(x -> x != null && TestNgXmlParser.accepts(x))
                .forEach(x -> testNgClasses.addAll(TestNgXmlParser.classesIn(x)));

        var reports = new ArrayList<Report>();
        for (var source : sources) {
            if (source.json() != null) {
                reports.add(new PlaywrightJsonParser(times, keys).parse(source.json()));
            } else if (TestNgXmlParser.accepts(source.xml())) {
                reports.add(new TestNgXmlParser(times, keys).parse(source.xml()));
            } else if (!repeats(source.xml(), testNgClasses)) {
                reports.add(new JUnitXmlParser(times, keys).parse(source.xml()));
            }
        }
        return reports;
    }

    /** Next to testng-results.xml, TestNG and Surefire write the same tests again as JUnit XML, with fewer details. */
    private static boolean repeats(XmlElement junitXml, Set<String> testNgClasses) {
        var classes = JUnitXmlParser.classesIn(junitXml);
        return !testNgClasses.isEmpty() && testNgClasses.containsAll(classes);
    }

    private static Framework framework(List<Report> reports) {
        var frameworks = reports.stream().map(Report::framework).distinct().toList();
        return frameworks.size() == 1 ? frameworks.getFirst() : Framework.OTHER;
    }

    /** When the tests ran, as far as the reports say it. */
    private record Period(Instant start, Instant end) {

        static Period of(List<Report> reports) {
            var containers = reports.stream().flatMap(r -> r.containers().stream()).toList();
            var attempts = reports.stream().flatMap(r -> r.tests().stream()).flatMap(t -> t.attempts().stream())
                    .map(Report.Attempt::result).toList();
            long duration = containers.stream().map(NewContainer::durationMs).filter(Objects::nonNull)
                    .mapToLong(Long::longValue).sum();
            var start = Stream.concat(containers.stream().map(NewContainer::startedAt),
                            attempts.stream().map(NewResult.NewAttempt::startedAt))
                    .filter(Objects::nonNull).min(Instant::compareTo);
            if (start.isEmpty()) {
                // New versions of Surefire write no times at all.
                var now = Instant.now();
                return new Period(now.minusMillis(duration), now);
            }
            var end = Stream.concat(containers.stream().map(c -> Times.end(c.startedAt(), c.durationMs())),
                            attempts.stream().map(NewResult.NewAttempt::finishedAt))
                    .filter(Objects::nonNull).max(Instant::compareTo);
            return new Period(start.get(), end.orElseGet(() -> start.get().plusMillis(duration)));
        }
    }

    // --- saving

    private void addResults(Run run, List<Report> reports, FileMatcher matcher, List<String> warnings) {
        int alreadyKnown = 0;
        int tooLarge = 0;
        for (var report : reports) {
            for (var test : report.tests()) {
                var description = test.description();
                var attempts = test.attempts();
                var named = matcher.namedLike(description.className(), description.methodName());
                for (int i = 0; i < attempts.size(); i++) {
                    var attempt = attempts.get(i);
                    var mentioned = matcher.mentioned(attempt.mentioned());
                    var found = new LinkedHashSet<>(mentioned.files());
                    int number = i + 1;
                    named.stream().filter(f -> FileMatcher.attemptOf(f, attempts.size()) == number)
                            .forEach(found::add);

                    var files = new ArrayList<ResultService.Upload>(attempt.included());
                    var missing = new ArrayList<>(mentioned.missing());
                    for (var file : found) {
                        String problem = problemOf(file);
                        if (problem == null) {
                            files.add(file);
                        } else {
                            missing.add(file.name() + " (" + problem + ")");
                        }
                    }
                    var request = description.withAttempt(attempt.result().withMissing(missing));
                    try {
                        if (!results.add(run.suiteName(), run.runIndex(), request, files).stored()) {
                            alreadyKnown++;
                        }
                    } catch (ResponseStatusException e) {
                        // One strange test must not stop all others.
                        if (e.getStatusCode() != HttpStatus.CONTENT_TOO_LARGE) {
                            throw e;
                        }
                        tooLarge++;
                    }
                }
            }
        }
        if (alreadyKnown > 0) {
            warnings.add(alreadyKnown + " results were already in the run and are ignored");
        }
        if (tooLarge > 0) {
            warnings.add(tooLarge + " results are too large and were left out");
        }
    }

    /** Reads the file once before the result is saved. A damaged screenshot must not stop an import halfway. */
    private static String problemOf(UploadedFile file) {
        try (var in = file.open()) {
            in.transferTo(OutputStream.nullOutputStream());
            return null;
        } catch (IOException e) {
            return "could not be read";
        } catch (ResponseStatusException e) {
            return "too large";
        }
    }
}
