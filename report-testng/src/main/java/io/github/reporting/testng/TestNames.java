package io.github.reporting.testng;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.testng.ITestNGMethod;
import org.testng.ITestResult;

/** Names and keys of tests. */
final class TestNames {

    /** What build tools call the suite and test when there is no testng.xml. */
    private static final Pattern DEFAULT_NAME = Pattern.compile("(?i)(surefire|command line|default|gradle) (suite|test)");

    /** The end of a default toString(), such as "User@1b28cdfa". It is different in every run. */
    private static final Pattern IDENTITY = Pattern.compile("@[0-9a-f]{3,8}\\b");

    private TestNames() {
    }

    static String containerOf(ITestResult result) {
        return result.getTestContext().getSuite().getName() + " / " + result.getTestContext().getName();
    }

    static boolean hasDefaultContainer(ITestResult result) {
        return DEFAULT_NAME.matcher(result.getTestContext().getSuite().getName()).matches()
                && DEFAULT_NAME.matcher(result.getTestContext().getName()).matches();
    }

    static String signatureOf(ITestNGMethod method) {
        return method.getMethodName() + Arrays.stream(method.getParameterTypes()).map(Class::getTypeName)
                .collect(Collectors.joining(", ", "(", ")"));
    }

    /** The same in every attempt and in every run of the suite. */
    static String keyOf(ITestResult result, ITestNGMethod preparedTest) {
        String instance = instanceOf(result);
        String key = (hasDefaultContainer(result) ? "" : "[" + containerOf(result) + "] ")
                + result.getTestClass().getName() + "#" + signatureOf(result.getMethod())
                + (instance == null ? "" : "(" + instance + ")")
                + (preparedTest == null ? "" : " for " + preparedTest.getMethodName())
                + parametersOf(result, Integer.MAX_VALUE);
        return key.length() <= 1000 ? key
                : key.substring(0, 900) + "..." + key.length() + "-" + Integer.toHexString(key.hashCode());
    }

    /** For example "pay (Chrome) [card, 100] #2". */
    static String displayNameOf(ITestResult result, ITestNGMethod preparedTest, int occurrence) {
        ITestNGMethod method = result.getMethod();
        String instance = instanceOf(result);
        boolean severalTests = result.getTestContext().getSuite().getXmlSuite().getTests().size() > 1;
        return method.getMethodName()
                + (instance == null ? "" : " (" + instance + ")")
                + (preparedTest == null ? "" : " for " + preparedTest.getMethodName())
                + parametersOf(result, 100)
                + (occurrence > 1 || method.isTest() && method.getInvocationCount() > 1 ? " #" + occurrence : "")
                + (severalTests ? " - " + result.getTestContext().getName() : "");
    }

    /** Tells objects of the same class apart: the name from {@code ITest}, or the parameters of the factory. */
    private static String instanceOf(ITestResult result) {
        if (result.getTestName() != null) {
            return result.getTestName();
        }
        Object[] parameters = result.getFactoryParameters();
        return parameters == null || parameters.length == 0 ? null : join(parameters, 100);
    }

    /** Only for tests. Configuration methods get objects from TestNG, such as the test context. */
    private static String parametersOf(ITestResult result, int longest) {
        return !result.getMethod().isTest() || result.getParameters().length == 0 ? ""
                : " [" + join(result.getParameters(), longest) + "]";
    }

    private static String join(Object[] values, int longest) {
        return Arrays.stream(values).map(value -> IDENTITY.matcher(textOf(value)).replaceAll(""))
                .map(text -> text.length() <= longest ? text : text.substring(0, longest) + "...")
                .collect(Collectors.joining(", "));
    }

    /** Objects are written by test authors, so even toString() can fail. */
    static String textOf(Object value) {
        try {
            if (value instanceof Object[]) {
                return Arrays.deepToString((Object[]) value);
            }
            return String.valueOf(value);
        } catch (RuntimeException e) {
            return value.getClass().getName() + " (toString failed: " + e.getClass().getName() + ")";
        }
    }
}
