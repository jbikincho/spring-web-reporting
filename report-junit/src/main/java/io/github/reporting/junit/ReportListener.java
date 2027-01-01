package io.github.reporting.junit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.github.reporting.client.Attachment;
import io.github.reporting.client.ReportSettings;
import io.github.reporting.client.RunReporter;
import io.github.reporting.client.Screenshots;
import io.github.reporting.client.TestAttempt;
import io.github.reporting.client.TestAttempt.Status;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.reporting.ReportEntry;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Reports JUnit 5 and 6 tests while they run. JUnit finds it by itself. It does nothing unless {@code report.url} is
 * set.
 *
 * <p>The run is finished when the process exits. Waiting for the end of the test plan is not enough: Surefire starts
 * another plan for every rerun of failed tests, and older versions also open another launcher session for it.
 */
public class ReportListener implements TestExecutionListener {

    /** One per process, shared by all plans. */
    private static final ReportListener.State STATE = new State();

    private static final Pattern ATTACHMENT = Pattern.compile("\\[\\[ATTACHMENT\\|([^\\]]+)]]");
    private static final Pattern FILE_ENTRY = Pattern.compile("(?i)screenshot|attachment");

    private volatile TestPlan plan;

    private static final class State {
        private final Optional<ReportSettings> settings = ReportSettings.load();
        private final Map<String, Integer> attempts = new ConcurrentHashMap<>();
        private final Map<String, Running> running = new ConcurrentHashMap<>();
        private final Set<String> failedContainers = ConcurrentHashMap.newKeySet();
        private RunReporter reporter;
        private int activePlans;

        synchronized void planStarted(TestPlan plan) {
            activePlans++;
            if (reporter == null && settings.isPresent()) {
                reporter = RunReporter.start(settings.get(), "JUNIT", (int) plan.countTestIdentifiers(TestIdentifier::isTest));
                Runtime.getRuntime().addShutdownHook(new Thread(this::exit, "test-report-exit"));
            }
        }

        synchronized void planFinished() {
            activePlans--;
        }

        private void exit() {
            boolean complete;
            synchronized (this) {
                complete = activePlans == 0;
            }
            reporter.close(complete);
        }

        synchronized RunReporter reporter() {
            return reporter;
        }
    }

    /** What is known about a test before it ends. */
    private static final class Running {
        private final int number;
        private final Instant started = Instant.now();
        private final StringBuffer stdout = new StringBuffer();
        private final StringBuffer stderr = new StringBuffer();
        private final List<Map.Entry<String, String>> entries = Collections.synchronizedList(new ArrayList<>());

        private Running(int number) {
            this.number = number;
        }
    }

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        plan = testPlan;
        STATE.planStarted(testPlan);
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        STATE.planFinished();
    }

    @Override
    public void executionStarted(TestIdentifier test) {
        if (STATE.reporter() == null) {
            return;
        }
        Running running = new Running(test.isTest() ? nextAttempt(test) : 0);
        STATE.running.put(test.getUniqueId(), running);
        if (test.isTest()) {
            STATE.reporter().report(describe(test, running.number, Status.RUNNING).started(running.started));
        }
    }

    @Override
    public void reportingEntryPublished(TestIdentifier test, ReportEntry entry) {
        Running running = STATE.running.get(test.getUniqueId());
        if (running == null) {
            return;
        }
        entry.getKeyValuePairs().forEach((key, value) -> {
            if (key.equals("stdout")) {
                running.stdout.append(value);
            } else if (key.equals("stderr")) {
                running.stderr.append(value);
            } else {
                running.entries.add(Map.entry(key, value));
            }
        });
    }

    @Override
    public void executionSkipped(TestIdentifier test, String reason) {
        if (STATE.reporter() != null) {
            skipAll(test, reason, null, "SKIPPED");
        }
    }

    @Override
    public void executionFinished(TestIdentifier test, TestExecutionResult result) {
        Running running = STATE.running.remove(test.getUniqueId());
        if (running == null) {
            return;
        }
        if (test.isTest()) {
            finishTest(test, running, result);
        } else {
            finishContainer(test, running, result);
        }
    }

    private void finishTest(TestIdentifier test, Running running, TestExecutionResult result) {
        Throwable error = result.getThrowable().orElse(null);
        Status status;
        switch (result.getStatus()) {
            case SUCCESSFUL:
                status = Status.PASSED;
                break;
            case ABORTED:
                status = Status.SKIPPED;
                break;
            default:
                status = Status.FAILED;
        }
        TestAttempt attempt = describe(test, running.number, status);
        addOutcome(attempt, test, running, result, error);
        if (status == Status.SKIPPED) {
            attempt.skip(error == null ? null : error.getMessage(), error);
        }
        STATE.reporter().report(attempt);
    }

    /**
     * A container is a class, or a method that generates tests. It is reported only when it fails itself, because its
     * tests then never start. For a class the reason is {@code @BeforeAll} or {@code @AfterAll}.
     */
    private void finishContainer(TestIdentifier container, Running running, TestExecutionResult result) {
        String id = container.getUniqueId();
        Throwable error = result.getThrowable().orElse(null);
        if (result.getStatus() == TestExecutionResult.Status.ABORTED) {
            skipAll(container, error == null ? null : error.getMessage(), error, "ABORTED");
            return;
        }
        boolean failed = result.getStatus() == TestExecutionResult.Status.FAILED;
        if (!failed && !STATE.failedContainers.contains(id)) {
            return;
        }
        STATE.failedContainers.add(id);
        TestAttempt attempt = describe(container, nextAttempt(container), failed ? Status.FAILED : Status.PASSED);
        if (isClass(container)) {
            attempt.displayName(nameOf(container) + " (setup or cleanup)").configMethod();
        }
        addOutcome(attempt, container, running, result, error);
        STATE.reporter().report(attempt);
    }

    private static void addOutcome(TestAttempt attempt, TestIdentifier test, Running running,
            TestExecutionResult result, Throwable error) {
        attempt.sourceStatus(result.getStatus().name()).started(running.started).finished(Instant.now());
        if (result.getStatus() == TestExecutionResult.Status.FAILED) {
            attempt.failure(error == null ? new AssertionError("JUnit reported no reason") : error);
        }
        attempt.attachments(Screenshots.take(test.getUniqueId()));
        addOutput(attempt, running);
    }

    /** Files can be named by {@code publishEntry("screenshot", path)} or by [[ATTACHMENT|path]] in the output. */
    private static void addOutput(TestAttempt attempt, Running running) {
        for (Map.Entry<String, String> entry : running.entries) {
            if (!FILE_ENTRY.matcher(entry.getKey()).find() || !attachFile(attempt, entry.getValue())) {
                attempt.extra(entry.getKey(), entry.getValue());
            }
        }
        attempt.stdout(attachMentionedFiles(attempt, running.stdout.toString()));
        attempt.stderr(attachMentionedFiles(attempt, running.stderr.toString()));
    }

    private static String attachMentionedFiles(TestAttempt attempt, String output) {
        Matcher mention = ATTACHMENT.matcher(output);
        while (mention.find()) {
            if (!attachFile(attempt, mention.group(1))) {
                attempt.missingAttachment(mention.group(1));
            }
        }
        return output.isEmpty() ? null : output;
    }

    private static boolean attachFile(TestAttempt attempt, String path) {
        try {
            Path file = Paths.get(path.trim());
            if (!Files.isRegularFile(file)) {
                return false;
            }
            attempt.attachments(List.of(Attachment.read(file)));
            return true;
        } catch (IOException | InvalidPathException e) {
            return false;
        }
    }

    /** Reports the tests of a skipped class one by one. Generated tests are unknown then, so their method is reported. */
    private void skipAll(TestIdentifier skipped, String reason, Throwable cause, String sourceStatus) {
        List<TestIdentifier> tests = new ArrayList<>();
        collectLeaves(skipped, tests);
        for (TestIdentifier test : tests) {
            // Tests that ran before their class was aborted already have a result.
            if (test.equals(skipped) || !STATE.attempts.containsKey(test.getUniqueId())) {
                STATE.reporter().report(describe(test, nextAttempt(test), Status.SKIPPED)
                        .sourceStatus(sourceStatus).started(Instant.now()).skip(reason, cause));
            }
        }
    }

    private void collectLeaves(TestIdentifier parent, List<TestIdentifier> leaves) {
        Set<TestIdentifier> children = plan.getChildren(parent);
        if (children.isEmpty()) {
            leaves.add(parent);
        }
        children.forEach(child -> collectLeaves(child, leaves));
    }

    private static int nextAttempt(TestIdentifier test) {
        return STATE.attempts.merge(test.getUniqueId(), 1, Integer::sum);
    }

    // --- description of a test

    private TestAttempt describe(TestIdentifier test, int number, Status status) {
        TestAttempt attempt = new TestAttempt(test.getUniqueId(), number, status)
                .displayName(nameOf(test))
                .tags(test.getTags().stream().map(tag -> tag.getName()).sorted().collect(Collectors.toList()));
        String className = classOf(test);
        attempt.className(className).container(className == null ? topContainerOf(test) : className);
        TestSource source = test.getSource().orElse(null);
        if (source instanceof MethodSource) {
            MethodSource method = (MethodSource) source;
            attempt.methodName(method.getMethodName())
                    .signature(method.getMethodName() + "(" + method.getMethodParameterTypes() + ")");
        }
        return attempt;
    }

    /** Names from below the class down to the test, for example "addsNumbers(int) [2] 7". */
    private String nameOf(TestIdentifier test) {
        String name = test.getDisplayName();
        if (isClass(test)) {
            return name;
        }
        Optional<TestIdentifier> parent = plan.getParent(test);
        while (parent.isPresent() && !isClass(parent.get()) && parent.get().getParentId().isPresent()) {
            name = parent.get().getDisplayName() + " " + name;
            parent = plan.getParent(parent.get());
        }
        return name;
    }

    private String classOf(TestIdentifier test) {
        for (Optional<TestIdentifier> t = Optional.of(test); t.isPresent(); t = plan.getParent(t.get())) {
            if (isClass(t.get())) {
                return ((ClassSource) t.get().getSource().get()).getClassName();
            }
        }
        return null;
    }

    private String topContainerOf(TestIdentifier test) {
        TestIdentifier top = test;
        Optional<TestIdentifier> parent = plan.getParent(test);
        while (parent.isPresent() && parent.get().getParentId().isPresent()) {
            top = parent.get();
            parent = plan.getParent(top);
        }
        return top.getDisplayName();
    }

    private static boolean isClass(TestIdentifier test) {
        return test.getSource().orElse(null) instanceof ClassSource;
    }
}
