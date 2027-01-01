package io.github.reporting.junit;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.reporting.client.Screenshots;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.opentest4j.TestAbortedException;

/**
 * Takes a screenshot when a test method, a {@code @BeforeEach} or an {@code @AfterEach} method fails, before
 * {@code @AfterEach} closes the browser. The browser, a Selenium WebDriver or a Playwright Page, is found in the fields of the test class or in the
 * parameters of the method.
 *
 * <p>Use it with {@code @ExtendWith(ScreenshotOnFailure.class)}, or for all tests with
 * {@code junit.jupiter.extensions.autodetection.enabled=true}.
 */
public class ScreenshotOnFailure implements InvocationInterceptor {

    @Override
    public void interceptTestMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method,
            ExtensionContext context) throws Throwable {
        proceed(invocation, method, context);
    }

    @Override
    public void interceptTestTemplateMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method,
            ExtensionContext context) throws Throwable {
        proceed(invocation, method, context);
    }

    @Override
    public void interceptBeforeEachMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method,
            ExtensionContext context) throws Throwable {
        proceed(invocation, method, context);
    }

    /** When the test failed before, its own screenshot is the useful one, and the browser may be closed by now. */
    @Override
    public void interceptAfterEachMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method,
            ExtensionContext context) throws Throwable {
        if (context.getExecutionException().isPresent()) {
            invocation.proceed();
        } else {
            proceed(invocation, method, context);
        }
    }

    /** For all these methods, the context and its id are those of the test, which the listener reports. */
    private static void proceed(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method,
            ExtensionContext context) throws Throwable {
        try {
            invocation.proceed();
        } catch (TestAbortedException e) {
            throw e;
        } catch (Throwable failure) {
            List<Object> candidates = new ArrayList<>(method.getArguments());
            context.getTestInstances().ifPresent(instances -> candidates.addAll(instances.getAllInstances()));
            Screenshots.capture(context.getUniqueId(), context.getRequiredTestClass().getSimpleName() + "_"
                    + context.getRequiredTestMethod().getName(), candidates);
            throw failure;
        }
    }
}
