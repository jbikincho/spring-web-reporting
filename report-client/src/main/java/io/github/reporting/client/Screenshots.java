package io.github.reporting.client;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Takes screenshots when a test fails, and keeps them until the listener sends the result.
 *
 * <p>Selenium and Playwright are used through reflection, so a project needs only the one it has. The idea of finding
 * the browser in the fields of the test comes from report-js (MIT), https://github.com/jbikincho/report-js.
 */
public final class Screenshots {

    private static final Map<String, List<Attachment>> WAITING = new ConcurrentHashMap<>();

    private Screenshots() {
    }

    /**
     * Takes one screenshot of every browser found in the given objects or in their fields.
     *
     * @param testId     the same id that is later passed to {@link #take}
     * @param candidates test instances and method arguments
     */
    public static void capture(String testId, String name, Collection<?> candidates) {
        List<Attachment> shots = new ArrayList<>();
        for (Object browser : findBrowsers(candidates)) {
            try {
                String suffix = shots.isEmpty() ? "" : "-" + (shots.size() + 1);
                shots.add(new Attachment(name.replaceAll("[^\\p{L}\\p{N}._-]+", "_") + suffix + ".png", "image/png",
                        screenshot(browser)));
            } catch (InvocationTargetException e) {
                Log.warn("The screenshot could not be taken: " + e.getCause());
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.warn("The screenshot could not be taken: " + e);
            }
        }
        add(testId, shots);
    }

    public static void add(String testId, Collection<Attachment> files) {
        if (!files.isEmpty()) {
            WAITING.computeIfAbsent(testId, id -> new ArrayList<>()).addAll(files);
        }
    }

    /** Returns the files of a test and forgets them. */
    public static List<Attachment> take(String testId) {
        List<Attachment> files = WAITING.remove(testId);
        return files == null ? List.of() : files;
    }

    private static Collection<Object> findBrowsers(Collection<?> candidates) {
        Map<Object, Object> found = new IdentityHashMap<>();
        List<Object> ordered = new ArrayList<>();
        for (Object candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            addBrowser(candidate, found, ordered);
            for (Class<?> c = candidate.getClass(); c != null && !c.getName().startsWith("java."); c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (!field.getType().isPrimitive()) {
                        try {
                            field.setAccessible(true);
                            addBrowser(unwrap(field.get(candidate)), found, ordered);
                        } catch (IllegalAccessException | RuntimeException e) {
                            // A field that cannot be read is not the browser we look for.
                        }
                    }
                }
            }
        }
        return ordered;
    }

    /**
     * Parallel tests often keep the browser in a ThreadLocal. One with an initial value is left alone, because reading
     * it could start a new browser.
     */
    private static Object unwrap(Object value) {
        return value != null && value.getClass() == ThreadLocal.class ? ((ThreadLocal<?>) value).get() : value;
    }

    private static void addBrowser(Object value, Map<Object, Object> found, List<Object> ordered) {
        if (value != null && (type(value, "org.openqa.selenium.TakesScreenshot") != null
                || type(value, "com.microsoft.playwright.Page") != null) && found.put(value, value) == null) {
            ordered.add(value);
        }
    }

    private static byte[] screenshot(Object browser) throws ReflectiveOperationException {
        Class<?> page = type(browser, "com.microsoft.playwright.Page");
        if (page != null) {
            return (byte[]) page.getMethod("screenshot").invoke(browser);
        }
        Class<?> selenium = type(browser, "org.openqa.selenium.TakesScreenshot");
        Class<?> outputType = Class.forName("org.openqa.selenium.OutputType", true, selenium.getClassLoader());
        Object bytes = outputType.getField("BYTES").get(null);
        return (byte[]) selenium.getMethod("getScreenshotAs", outputType).invoke(browser, bytes);
    }

    /** The named interface if the value implements it, otherwise null. */
    private static Class<?> type(Object value, String name) {
        List<Class<?>> open = new ArrayList<>();
        for (Class<?> c = value.getClass(); c != null; c = c.getSuperclass()) {
            open.addAll(List.of(c.getInterfaces()));
        }
        while (!open.isEmpty()) {
            Class<?> c = open.remove(open.size() - 1);
            if (c.getName().equals(name)) {
                return c;
            }
            open.addAll(List.of(c.getInterfaces()));
        }
        return null;
    }
}
