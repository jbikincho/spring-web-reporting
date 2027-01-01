package io.github.reporting.server.importer;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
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
import tools.jackson.databind.JsonNode;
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

    /** The content of a report file. One of the two is set. */
    private record Content(XmlElement xml, JsonNode json) {
    }

    /**
     * What is remembered about a report file after the first reading.
     *
     * @param classes the classes of a JUnit or TestNG file
     */
    private record Source(UploadedFile file, String sha256, Framework framework, Set<String> classes, String hostname,
            Period period) {
    }

    /**
     * Reads every file twice. The first time checks all of them and finds out when the tests ran, before a run is
     * created. The second time saves them. Only one file is in memory at a time, because an upload can have gigabytes.
     */
    Run add(String suite, UploadedFiles upload, Options options) throws IOException, XMLStreamException {
        var times = new Times(options.zone());
        var warnings = new ArrayList<>(upload.warnings());
        var sources = check(upload.files(), times, warnings);
        if (sources.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No test report was found in the upload"
                    + (warnings.isEmpty() ? "" : ". " + String.join(". ", warnings)));
        }
        var testNgClasses = sources.stream().filter(s -> s.framework() == Framework.TESTNG)
                .flatMap(s -> s.classes().stream()).collect(Collectors.toSet());
        var reports = sources.stream().filter(s -> !repeats(s, testNgClasses)).toList();

        var period = Period.of(reports.stream().map(Source::period).toList());
        var wanted = options.run();
        var run = runs.start(suite, new StartRun(wanted.title(), wanted.externalKey(), framework(reports),
                wanted.startedAt() == null ? period.start() : wanted.startedAt(),
                reports.stream().map(Source::hostname).filter(Objects::nonNull).findFirst().orElse(null),
                null, wanted.meta())).run();
        if (run.finished()) {
            throw new RunFinishedException(run);
        }

        var reportFiles = sources.stream().map(Source::file).collect(Collectors.toSet());
        var matcher = new FileMatcher(upload.files().stream().filter(f -> !reportFiles.contains(f)).toList());
        var keys = new Report.Keys();
        var counts = new Counts();
        for (var source : sources) {
            byte[] bytes = read(source.file());
            store.addRawReport(run.id(), source.file().name(), source.file().contentType(), source.sha256(), bytes);
            if (reports.contains(source)) {
                var report = parse(content(source.file(), bytes), times, keys);
                store.addContainers(run.id(), source.file().name(), source.sha256(), report.containers());
                addResults(run, report, matcher, counts);
            }
        }
        counts.addTo(warnings);
        store.addWarnings(run.id(), warnings);
        return options.finish() ? runs.finish(suite, run.runIndex(), period.end()) : runs.touch(suite, run.runIndex());
    }

    // --- reading

    private List<Source> check(List<UploadedFile> files, Times times, List<String> warnings) throws IOException {
        var sources = new ArrayList<Source>();
        var known = new HashSet<String>();
        for (var file : files) {
            if (!isXml(file) && !file.name().toLowerCase().endsWith(".json")) {
                if (file.required()) {
                    warnings.add(file.name() + " is not a report: only XML, JSON and ZIP files can be imported");
                }
                continue;
            }
            try {
                byte[] bytes = read(file);
                var content = content(file, bytes);
                if (isReport(content)) {
                    String sha256 = sha256(bytes);
                    // The same file twice in one upload is a mistake, not two runs of its tests.
                    if (known.add(file.name() + " " + sha256)) {
                        sources.add(source(file, sha256, content, times));
                    }
                } else if (content.json() != null && content.json().isMissingNode()) {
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

    private static Source source(UploadedFile file, String sha256, Content content, Times times) {
        var report = parse(content, times, new Report.Keys());
        var classes = content.xml() == null ? List.<String>of()
                : TestNgXmlParser.accepts(content.xml()) ? TestNgXmlParser.classesIn(content.xml())
                : JUnitXmlParser.classesIn(content.xml());
        return new Source(file, sha256, report.framework(), Set.copyOf(classes), report.hostname(), Period.of(report));
    }

    private static boolean isXml(UploadedFile file) {
        return file.name().toLowerCase().endsWith(".xml");
    }

    private static byte[] read(UploadedFile file) throws IOException {
        try (var in = file.open()) {
            return in.readAllBytes();
        }
    }

    private Content content(UploadedFile file, byte[] bytes) throws XMLStreamException {
        return isXml(file) ? new Content(XmlElement.parse(new ByteArrayInputStream(bytes)), null)
                : new Content(null, json.readTree(bytes));
    }

    private static boolean isReport(Content content) {
        return content.xml() != null ? JUnitXmlParser.accepts(content.xml()) || TestNgXmlParser.accepts(content.xml())
                : content.json() != null && PlaywrightJsonParser.accepts(content.json());
    }

    private static Report parse(Content content, Times times, Report.Keys keys) {
        return content.json() != null ? new PlaywrightJsonParser(times, keys).parse(content.json())
                : TestNgXmlParser.accepts(content.xml()) ? new TestNgXmlParser(times, keys).parse(content.xml())
                : new JUnitXmlParser(times, keys).parse(content.xml());
    }

    /** Next to testng-results.xml, TestNG and Surefire write the same tests again as JUnit XML, with fewer details. */
    private static boolean repeats(Source source, Set<String> testNgClasses) {
        return source.framework() == Framework.JUNIT && !testNgClasses.isEmpty()
                && testNgClasses.containsAll(source.classes());
    }

    private static Framework framework(List<Source> reports) {
        var frameworks = reports.stream().map(Source::framework).distinct().toList();
        return frameworks.size() == 1 ? frameworks.getFirst() : Framework.OTHER;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java version has SHA-256", e);
        }
    }

    /** When the tests ran, as far as the reports say it. */
    private record Period(Instant start, Instant end, long durationMs) {

        static Period of(Report report) {
            var containers = report.containers();
            var attempts = report.tests().stream().flatMap(t -> t.attempts().stream())
                    .map(Report.Attempt::result).toList();
            return new Period(
                    Stream.concat(containers.stream().map(NewContainer::startedAt),
                                    attempts.stream().map(NewResult.NewAttempt::startedAt))
                            .filter(Objects::nonNull).min(Instant::compareTo).orElse(null),
                    Stream.concat(containers.stream().map(c -> Times.end(c.startedAt(), c.durationMs())),
                                    attempts.stream().map(NewResult.NewAttempt::finishedAt))
                            .filter(Objects::nonNull).max(Instant::compareTo).orElse(null),
                    containers.stream().map(NewContainer::durationMs).filter(Objects::nonNull)
                            .mapToLong(Long::longValue).sum());
        }

        /** The whole run. Its start and end are always set. */
        static Period of(List<Period> periods) {
            long duration = periods.stream().mapToLong(Period::durationMs).sum();
            var start = periods.stream().map(Period::start).filter(Objects::nonNull).min(Instant::compareTo);
            if (start.isEmpty()) {
                // New versions of Surefire write no times at all.
                var now = Instant.now();
                return new Period(now.minusMillis(duration), now, duration);
            }
            var end = periods.stream().map(Period::end).filter(Objects::nonNull).max(Instant::compareTo);
            return new Period(start.get(), end.orElseGet(() -> start.get().plusMillis(duration)), duration);
        }
    }

    // --- saving

    private static final class Counts {
        private int alreadyKnown;
        private int tooLarge;

        void addTo(List<String> warnings) {
            if (alreadyKnown > 0) {
                warnings.add(alreadyKnown + " results were already in the run and are ignored");
            }
            if (tooLarge > 0) {
                warnings.add(tooLarge + " results are too large and were left out");
            }
        }
    }

    private void addResults(Run run, Report report, FileMatcher matcher, Counts counts) {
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
                        counts.alreadyKnown++;
                    }
                } catch (ResponseStatusException e) {
                    // One strange test must not stop all others.
                    if (e.getStatusCode() != HttpStatus.CONTENT_TOO_LARGE) {
                        throw e;
                    }
                    counts.tooLarge++;
                }
            }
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
