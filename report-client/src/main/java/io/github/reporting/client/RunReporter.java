package io.github.reporting.client;

import java.io.IOException;
import java.net.InetAddress;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends the results of one test process to the report server.
 *
 * <p>Nothing here ever fails a test. A failed test is sent at once, and its thread waits a moment for the answer, so
 * the failure is safe even if the process crashes right after it. Everything else is sent in the background. While the
 * server cannot be reached, nobody waits, and results are kept and sent when it is back.
 */
public final class RunReporter {

    private static final Pattern RUN_INDEX = Pattern.compile("\"runIndex\"\\s*:\\s*(\\d+)");
    private static final long MAX_WAITING_CHARACTERS = 100_000_000;

    /** Times that the tests of this class make shorter. */
    static final class Timing {
        Duration waitForFailure = Duration.ofSeconds(5);
        Duration waitAtEnd = Duration.ofSeconds(60);
        Duration waitAtEndWithoutServer = Duration.ofSeconds(3);
        Duration heartbeat = Duration.ofMinutes(1);
        Duration longestPause = Duration.ofSeconds(10);
    }

    private final ReportSettings settings;
    private final Timing timing;
    private final ReportApi api;
    private final CompletableFuture<Long> run = new CompletableFuture<>();
    private final ExecutorService failures = Executors.newFixedThreadPool(4, daemon("failures"));
    private final ExecutorService others = Executors.newFixedThreadPool(4, daemon("results"));
    private final ScheduledExecutorService heartbeat = Executors.newScheduledThreadPool(1, daemon("heartbeat"));

    /** Attempts whose result is known, so a "running" message that is still waiting is not needed any more. */
    private final Set<String> ended = ConcurrentHashMap.newKeySet();
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicLong waitingCharacters = new AtomicLong();
    private final AtomicInteger lost = new AtomicInteger();
    private final AtomicInteger alreadyKnown = new AtomicInteger();
    private volatile boolean reachable = true;
    private volatile boolean closing;
    private volatile boolean givingUp;
    private volatile boolean refused;

    /**
     * Starts the run in the background.
     *
     * @param framework     "JUNIT", "TESTNG", "PLAYWRIGHT" or "OTHER"
     * @param expectedTests planned number of tests, or null
     */
    public static RunReporter start(ReportSettings settings, String framework, Integer expectedTests) {
        return start(settings, framework, expectedTests, new Timing());
    }

    static RunReporter start(ReportSettings settings, String framework, Integer expectedTests, Timing timing) {
        RunReporter reporter = new RunReporter(settings, timing);
        // With a shared run, one process knows only its own part of the tests.
        String request = reporter.startRequest(framework, settings.externalKey == null ? expectedTests : null);
        daemon("start").newThread(() -> reporter.startRun(request)).start();
        long period = timing.heartbeat.toMillis();
        reporter.heartbeat.scheduleAtFixedRate(reporter::sendHeartbeat, period, period, TimeUnit.MILLISECONDS);
        return reporter;
    }

    private RunReporter(ReportSettings settings, Timing timing) {
        this.settings = settings;
        this.timing = timing;
        this.api = new ReportApi(settings);
    }

    public void report(TestAttempt attempt) {
        if (refused) {
            lost.incrementAndGet();
            return;
        }
        String json = attempt.toJson();
        boolean running = attempt.status() == TestAttempt.Status.RUNNING;
        if (!running) {
            ended.add(attempt.id());
        }
        long size = json.length();
        for (Attachment file : attempt.attachments()) {
            size += file.content().length;
        }
        if (waitingCharacters.get() + size > MAX_WAITING_CHARACTERS) {
            // The server has been away for long. Only the short form is kept, to protect the memory of the tests.
            json = attempt.toJson(List.of(), false);
            size = json.length();
            submit(attempt, json, List.of(), size, running);
        } else {
            submit(attempt, json, attempt.attachments(), size, running);
        }
    }

    private void submit(TestAttempt attempt, String json, List<Attachment> files, long size, boolean running) {
        pending.incrementAndGet();
        waitingCharacters.addAndGet(size);
        boolean failed = attempt.status() == TestAttempt.Status.FAILED;
        Future<?> sent = (failed ? failures : others).submit(() -> {
            try {
                if (!(running && ended.contains(attempt.id()))) {
                    send(attempt, json, files, running);
                }
            } finally {
                waitingCharacters.addAndGet(-size);
                pending.decrementAndGet();
            }
        });
        if (failed && reachable) {
            waitFor(sent);
        }
    }

    private void waitFor(Future<?> sent) {
        // A test with a timeout can leave its thread interrupted. That must not shorten this wait.
        boolean interrupted = Thread.interrupted();
        long end = System.nanoTime() + timing.waitForFailure.toNanos();
        // Ends early when it turns out that the server cannot be reached.
        while (reachable && !refused && !sent.isDone()) {
            if (System.nanoTime() > end) {
                reachable = false;
            }
            try {
                sent.get(20, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Not sent yet.
            } catch (InterruptedException e) {
                interrupted = true;
                break;
            } catch (ExecutionException e) {
                Log.warn("A result could not be sent: " + e.getCause());
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Sends what is left and finishes the run, if that is the job of this process.
     *
     * @param complete false when the process ends in the middle of a test. The run then stays in progress.
     */
    public void close(boolean complete) {
        closing = true;
        heartbeat.shutdownNow();
        failures.shutdown();
        others.shutdown();
        long start = System.nanoTime();
        while (pending.get() > 0 || !run.isDone()) {
            long waited = System.nanoTime() - start;
            Duration limit = reachable ? timing.waitAtEnd : timing.waitAtEndWithoutServer;
            if (refused || waited > limit.toNanos() || !pause(20)) {
                break;
            }
        }
        givingUp = true;
        failures.shutdownNow();
        others.shutdownNow();

        int notSent = lost.get() + pending.get();
        if (!run.isDone()) {
            Log.warn("The report server " + settings.url + " could not be used. " + notSent + " results were not sent");
            return;
        }
        if (alreadyKnown.get() > 0) {
            Log.warn(alreadyKnown.get() + " results were already in the run and are ignored. Is report.externalKey "
                    + "the same for two test runs?");
        }
        if (notSent > 0) {
            Log.warn(notSent + " results could not be sent, so the run is not marked as finished");
        } else if (complete && settings.finish) {
            finishRun(run.join());
        }
    }

    // --- background work

    private void startRun(String request) {
        for (int attempt = 0; !givingUp; attempt++) {
            try {
                HttpResponse<String> response = api.start(request);
                Matcher index = RUN_INDEX.matcher(response.body());
                if (isSuccess(response) && index.find()) {
                    reachable = true;
                    long number = Long.parseLong(index.group(1));
                    Log.info("Report: " + settings.url + "/suites/" + settings.suite + "/runs/" + number);
                    run.complete(number);
                    return;
                }
                if (!isTemporary(response)) {
                    refused = true;
                    Log.warn("The report server refused to start a run: " + describe(response));
                    return;
                }
                reachable = false;
            } catch (IOException | InterruptedException e) {
                noteUnreachable(e);
            }
            if (!pauseBeforeRetry(attempt)) {
                return;
            }
        }
    }

    private void send(TestAttempt attempt, String json, List<Attachment> files, boolean running) {
        long runIndex;
        try {
            runIndex = run.get();
        } catch (InterruptedException | ExecutionException e) {
            lost.incrementAndGet();
            return;
        }
        String body = json;
        List<Attachment> attachments = files;
        // Without its files, the result was already shortened while it was waiting.
        boolean withOutput = attempt.hasOutput() && files.size() == attempt.attachments().size();
        for (int i = 0; !givingUp; i++) {
            try {
                HttpResponse<String> response = api.result(runIndex, body, attachments);
                if (isSuccess(response)) {
                    reachable = true;
                    if (!running && i == 0 && response.body().contains("\"stored\":false")) {
                        alreadyKnown.incrementAndGet();
                    }
                    return;
                }
                if (response.statusCode() == 413 && (withOutput || !attachments.isEmpty())) {
                    // The server does not say what is too large. Without the largest part, the others are worth a try.
                    Attachment largest = attachments.stream()
                            .max(Comparator.comparingInt(file -> file.content().length)).orElse(null);
                    if (withOutput && (largest == null || largest.content().length <= body.length())) {
                        withOutput = false;
                    } else {
                        attachments = attachments.stream().filter(file -> file != largest)
                                .collect(Collectors.toList());
                    }
                    body = attempt.toJson(attachments, withOutput);
                    continue;
                }
                if (!isTemporary(response)) {
                    lost.incrementAndGet();
                    Log.warn("A result was refused: " + describe(response));
                    return;
                }
                reachable = false;
            } catch (IOException | InterruptedException e) {
                noteUnreachable(e);
            }
            if (!pauseBeforeRetry(i)) {
                break;
            }
        }
        lost.incrementAndGet();
    }

    private void finishRun(long runIndex) {
        for (int i = 0; i < 3; i++) {
            try {
                HttpResponse<String> response = api.finish(runIndex);
                if (isSuccess(response)) {
                    return;
                }
                Log.warn("The run could not be finished: " + describe(response));
                if (!isTemporary(response)) {
                    return;
                }
            } catch (IOException | InterruptedException e) {
                Log.warn("The run could not be finished: " + e);
            }
            pause(500);
        }
    }

    private void sendHeartbeat() {
        if (run.isDone()) {
            try {
                api.heartbeat(run.join());
            } catch (IOException | InterruptedException e) {
                // The next one may get through.
            }
        }
    }

    // --- helpers

    private String startRequest(String framework, Integer expectedTests) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("framework", framework);
        // A key of our own makes it safe to repeat the request when its answer got lost.
        request.put("externalKey", settings.externalKey == null ? "auto-" + UUID.randomUUID() : settings.externalKey);
        request.put("title", settings.title);
        request.put("startedAt", Instant.now());
        request.put("hostname", hostname());
        request.put("expectedTests", expectedTests);
        List<Object> meta = new ArrayList<>();
        settings.meta.forEach((name, value) -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", name);
            entry.put("value", value);
            meta.add(entry);
        });
        request.put("meta", meta);
        return Json.write(request);
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return null;
        }
    }

    private void noteUnreachable(Exception e) {
        if (reachable && !givingUp) {
            Log.warn("The report server " + settings.url + " does not answer (" + e + "). Trying again in the background");
        }
        reachable = false;
    }

    private boolean pauseBeforeRetry(int attempt) {
        long end = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.min(timing.longestPause.toMillis(), 250L << Math.min(attempt, 10)));
        // At the end there is little time left, so a long pause is cut short.
        while (System.nanoTime() < end) {
            if (!pause(100)) {
                return false;
            }
            if (closing) {
                return pause(100);
            }
        }
        return true;
    }

    private static boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    private static boolean isSuccess(HttpResponse<?> response) {
        return response.statusCode() / 100 == 2;
    }

    private static boolean isTemporary(HttpResponse<?> response) {
        return response.statusCode() >= 500 || response.statusCode() == 429;
    }

    private static String describe(HttpResponse<String> response) {
        String body = response.body();
        return response.statusCode() + " " + (body.length() > 300 ? body.substring(0, 300) : body);
    }

    private static ThreadFactory daemon(String name) {
        return task -> {
            Thread thread = new Thread(task, "test-report-" + name);
            thread.setDaemon(true);
            return thread;
        };
    }
}
