package io.github.reporting.testng;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import io.github.reporting.client.MentionedFiles;
import io.github.reporting.client.ReportSettings;
import io.github.reporting.client.RunReporter;
import io.github.reporting.client.Screenshots;
import io.github.reporting.client.TestAttempt;
import io.github.reporting.client.TestAttempt.Status;
import org.testng.IAlterSuiteListener;
import org.testng.IConfigurationListener;
import org.testng.IExecutionListener;
import org.testng.ISuite;
import org.testng.ISuiteListener;
import org.testng.ITestListener;
import org.testng.ITestNGMethod;
import org.testng.ITestResult;
import org.testng.Reporter;
import org.testng.SkipException;
import org.testng.annotations.CustomAttribute;
import org.testng.annotations.Test;
import org.testng.xml.XmlSuite;

/**
 * Reports TestNG tests while they run. TestNG finds it by itself. It does nothing unless {@code report.url} is set.
 *
 * <p>When a test or a configuration method fails, it also takes a screenshot of the browser in the fields of the test
 * class. TestNG calls it before {@code @AfterMethod}, so the browser is still open.
 *
 * <p>The run is finished when the process exits, because Surefire can execute TestNG several times to repeat failed
 * tests. Surefire 3.6 and newer also starts TestNG in "dry run" mode to find the tests. Every test seems to pass then,
 * so nothing is reported in that mode.
 */
public class ReportListener implements IAlterSuiteListener, IExecutionListener, ISuiteListener, ITestListener,
        IConfigurationListener {

    /** One per process, shared by all executions. */
    private static final State STATE = new State();

    private static final class State {
        private final Optional<ReportSettings> settings = ReportSettings.load();
        private final Attempts attempts = new Attempts();
        private final Set<String> finished = ConcurrentHashMap.newKeySet();
        private final ConcurrentHashMap<String, Attempts.Attempt> running = new ConcurrentHashMap<>();
        private volatile RunReporter reporter;
        private int activeExecutions;
        private boolean severalSuites;

        synchronized void executionStarted() {
            activeExecutions++;
            attempts.nextExecution();
        }

        synchronized void executionFinished() {
            activeExecutions--;
        }

        /** TestNG tells the tests of a suite only when it starts, so the total of several suites is not known in time. */
        synchronized void suitesLoaded(List<XmlSuite> suites) {
            severalSuites = suites.size() > 1 || suites.stream().anyMatch(suite -> !suite.getChildSuites().isEmpty());
        }

        synchronized void suiteStarted(ISuite suite) {
            if (reporter == null && settings.isPresent()) {
                reporter = RunReporter.start(settings.get(), "TESTNG", severalSuites ? null : countTests(suite));
                Runtime.getRuntime().addShutdownHook(new Thread(this::exit, "test-report-exit"));
            }
        }

        private void exit() {
            boolean complete;
            synchronized (this) {
                complete = activeExecutions == 0;
            }
            reporter.close(complete);
        }
    }

    // --- events

    /** Changes nothing. It is the only event that shows all suites before the first one starts. */
    @Override
    public void alter(List<XmlSuite> suites) {
        if (!isDryRun()) {
            STATE.suitesLoaded(suites);
        }
    }

    @Override
    public void onExecutionStart() {
        if (!isDryRun()) {
            STATE.executionStarted();
        }
    }

    @Override
    public void onExecutionFinish() {
        if (!isDryRun()) {
            STATE.executionFinished();
        }
    }

    @Override
    public void onStart(ISuite suite) {
        if (!isDryRun()) {
            STATE.suiteStarted(suite);
        }
    }

    @Override
    public void onTestStart(ITestResult result) {
        // The second check is for projects that also name this listener in testng.xml.
        if (isOff() || STATE.running.containsKey(result.id())) {
            return;
        }
        Attempts.Attempt attempt = STATE.attempts.start(result, TestNames.keyOf(result, null));
        STATE.running.put(result.id(), attempt);
        STATE.reporter.report(describe(result, null, attempt, Status.RUNNING).started(startOf(result)));
    }

    @Override
    public void onTestSuccess(ITestResult result) {
        finish(result, null, Status.PASSED);
    }

    @Override
    public void onTestFailure(ITestResult result) {
        finish(result, null, Status.FAILED);
    }

    /** TestNG counts this as passed, because enough of the other invocations passed. */
    @Override
    public void onTestFailedButWithinSuccessPercentage(ITestResult result) {
        finish(result, null, Status.PASSED);
    }

    /** TestNG also calls a failed attempt "skipped" when the test is going to be retried. */
    @Override
    public void onTestSkipped(ITestResult result) {
        finish(result, null, result.wasRetried() ? Status.FAILED : Status.SKIPPED);
    }

    @Override
    public void onConfigurationSuccess(ITestResult result, ITestNGMethod test) {
        finish(result, test, Status.PASSED);
    }

    @Override
    public void onConfigurationFailure(ITestResult result, ITestNGMethod test) {
        finish(result, test, Status.FAILED);
    }

    @Override
    public void onConfigurationSkip(ITestResult result, ITestNGMethod test) {
        finish(result, test, Status.SKIPPED);
    }

    // --- results

    /** @param preparedTest the test that a {@code @BeforeMethod} or {@code @AfterMethod} belongs to, otherwise null */
    private static void finish(ITestResult result, ITestNGMethod preparedTest, Status status) {
        if (isOff() || !STATE.finished.add(result.id())) {
            return;
        }
        Attempts.Attempt number = STATE.running.remove(result.id());
        if (number == null) {
            // Configuration methods, and tests without a start event, such as those whose data provider failed.
            number = STATE.attempts.start(result, TestNames.keyOf(result, preparedTest));
        }
        STATE.attempts.finish(result, number, status);

        TestAttempt attempt = describe(result, preparedTest, number, status)
                .sourceStatus(sourceStatusOf(result.getStatus())).started(startOf(result)).finished(endOf(result));
        Throwable error = result.getThrowable();
        if (status == Status.SKIPPED) {
            attempt.skip(skipReasonOf(result), error);
        } else if (status == Status.FAILED || error != null) {
            attempt.failure(error == null ? new AssertionError("TestNG reported no reason") : error);
        }
        if (status == Status.FAILED) {
            addScreenshots(attempt, result);
        }
        for (String name : result.getAttributeNames()) {
            MentionedFiles.addEntry(attempt, name, TestNames.textOf(result.getAttribute(name)));
        }
        attempt.stdout(MentionedFiles.addFrom(attempt, String.join("\n", Reporter.getOutput(result))));
        STATE.reporter.report(attempt);
    }

    private static TestAttempt describe(ITestResult result, ITestNGMethod preparedTest, Attempts.Attempt number,
            Status status) {
        ITestNGMethod method = result.getMethod();
        TestAttempt attempt = new TestAttempt(number.testKey(), number.number, status)
                .className(result.getTestClass().getName())
                .container(TestNames.containerOf(result))
                .methodName(method.getMethodName())
                .displayName(TestNames.displayNameOf(result, preparedTest, number.occurrence()))
                .signature(TestNames.signatureOf(method))
                .description(method.getDescription())
                .parameters(Arrays.stream(result.getParameters())
                        .map(p -> p == null ? null : TestNames.textOf(p)).collect(Collectors.toList()))
                .tags(Arrays.stream(method.getGroups()).sorted().collect(Collectors.toList()))
                .dependsOn(List.of(method.getMethodsDependedUpon()), List.of(method.getGroupsDependedUpon()))
                .dataProvider(dataProviderOf(method));
        if (!method.isTest()) {
            attempt.configMethod();
        }
        if (!TestNames.hasDefaultContainer(result)) {
            attempt.extra("Suite and test", TestNames.containerOf(result));
        }
        if (method.getAttributes() != null) {
            for (CustomAttribute attribute : method.getAttributes()) {
                attempt.extra(attribute.name(), String.join(", ", attribute.values()));
            }
        }
        return attempt;
    }

    /** After a timeout the test can still be using the browser in its own thread, and Playwright does not allow two. */
    private static void addScreenshots(TestAttempt attempt, ITestResult result) {
        if (ITestResult.wasFailureDueToTimeout(result)) {
            return;
        }
        List<Object> candidates = new ArrayList<>(Arrays.asList(result.getParameters()));
        candidates.add(result.getInstance());
        Screenshots.capture(result.id(), result.getTestClass().getRealClass().getSimpleName() + "_"
                + result.getMethod().getMethodName(), candidates);
        attempt.attachments(Screenshots.take(result.id()));
    }

    private static String skipReasonOf(ITestResult result) {
        Throwable error = result.getThrowable();
        String message = error == null ? null : TestNames.textOf(error.getMessage());
        String failedSetup = result.getSkipCausedBy().stream().filter(Objects::nonNull).filter(m -> !m.isTest())
                .map(ITestNGMethod::getMethodName).distinct().collect(Collectors.joining(", "));
        if (!failedSetup.isEmpty() && !(error instanceof SkipException)) {
            return "Not run because " + failedSetup + " failed" + (message == null ? "" : ": " + message);
        }
        return message;
    }

    /** The names TestNG uses in testng-results.xml. */
    private static String sourceStatusOf(int status) {
        switch (status) {
            case ITestResult.SUCCESS:
                return "PASS";
            case ITestResult.FAILURE:
                return "FAIL";
            case ITestResult.SKIP:
                return "SKIP";
            case ITestResult.SUCCESS_PERCENTAGE_FAILURE:
                return "SUCCESS_PERCENTAGE_FAILURE";
            default:
                return String.valueOf(status);
        }
    }

    private static Instant startOf(ITestResult result) {
        return result.getStartMillis() > 0 ? Instant.ofEpochMilli(result.getStartMillis()) : Instant.now();
    }

    private static Instant endOf(ITestResult result) {
        return result.getEndMillis() >= result.getStartMillis() && result.getEndMillis() > 0
                ? Instant.ofEpochMilli(result.getEndMillis()) : Instant.now();
    }

    // --- helpers

    private static boolean isOff() {
        return STATE.reporter == null || isDryRun();
    }

    private static boolean isDryRun() {
        return Boolean.getBoolean("testng.mode.dryrun");
    }

    /** Unknown when there are data providers, because they are asked only when their test starts. */
    private static Integer countTests(ISuite suite) {
        int count = 0;
        for (ITestNGMethod method : suite.getAllMethods()) {
            if (dataProviderOf(method) != null) {
                return null;
            }
            count += Math.max(1, method.getInvocationCount());
        }
        return count;
    }

    private static String dataProviderOf(ITestNGMethod testMethod) {
        Method method = testMethod.getConstructorOrMethod().getMethod();
        if (method == null || !testMethod.isTest()) {
            return null;
        }
        Test onMethod = method.getAnnotation(Test.class);
        if (onMethod != null && !onMethod.dataProvider().isEmpty()) {
            return onMethod.dataProvider();
        }
        for (Class<?> c = testMethod.getRealClass(); c != null; c = c.getSuperclass()) {
            Test onClass = c.getAnnotation(Test.class);
            if (onClass != null && !onClass.dataProvider().isEmpty()) {
                return onClass.dataProvider();
            }
        }
        return null;
    }
}
