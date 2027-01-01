package io.github.reporting.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;

class ScreenshotsTest {

    private static class BaseTest {
        @SuppressWarnings("unused")
        private final TakesScreenshot driver = new TakesScreenshot() {
            @Override
            public <X> X getScreenshotAs(OutputType<X> target) {
                return target.convertFromPngBytes(new byte[] {1, 2, 3});
            }
        };
    }

    private static class LoginTest extends BaseTest {
        @SuppressWarnings("unused")
        private final String name = "no browser";
    }

    @Test
    void findsSeleniumInTheBaseClass() {
        Screenshots.capture("id", "LoginTest_log in", List.of(new LoginTest()));

        var files = Screenshots.take("id");
        assertThat(files).hasSize(1);
        assertThat(files.getFirst().name()).isEqualTo("LoginTest_log_in.png");
        assertThat(files.getFirst().content()).containsExactly(1, 2, 3);
        assertThat(Screenshots.take("id")).isEmpty();
    }

    @Test
    void brokenBrowserDoesNotHideTheFailure() {
        TakesScreenshot closed = new TakesScreenshot() {
            @Override
            public <X> X getScreenshotAs(OutputType<X> target) {
                throw new IllegalStateException("The browser is closed");
            }
        };

        Screenshots.capture("id", "a", List.of(closed));

        assertThat(Screenshots.take("id")).isEmpty();
    }

    @Test
    void browserInAThreadLocalIsFoundButNeverCreated() {
        class ParallelTest {
            @SuppressWarnings("unused")
            final ThreadLocal<Object> driver = new ThreadLocal<>();
            @SuppressWarnings("unused")
            final ThreadLocal<Object> lazy = ThreadLocal.withInitial(() -> {
                throw new AssertionError("A new browser was started");
            });
        }
        var test = new ParallelTest();
        test.driver.set(new BaseTest().driver);

        Screenshots.capture("id", "a", List.of(test));

        assertThat(Screenshots.take("id")).hasSize(1);
    }
}
