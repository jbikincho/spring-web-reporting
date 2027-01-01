package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 12 tests: 6 passed, 4 failed (one of them passes when it is repeated) and 2 skipped. */
class CartTest {

    private static int flakyCalls;

    @Test
    @Tag("smoke")
    void addsItem() {
        System.out.println("Adding an item");
        System.err.println("A warning");
    }

    @Test
    void totalIsWrong(TestReporter reporter) throws Exception {
        Path picture = Files.write(Files.createTempFile("total", ".png"), new byte[] {1, 2, 3});
        reporter.publishEntry("screenshot", picture.toString());
        reporter.publishEntry("browser", "none");
        assertEquals(118, 157, "Cart total");
    }

    @Test
    void breaks() {
        throw new IllegalStateException("No connection");
    }

    /** Passes on the second try, when Surefire repeats failed tests. */
    @Test
    void flaky() {
        assertEquals(2, ++flakyCalls);
    }

    @Test
    @Disabled("Waiting for the new API")
    void later() {
    }

    @Test
    void onlyInStaging() {
        assumeTrue(false, "Not in staging");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 99})
    void quantity(int quantity) {
    }

    @ParameterizedTest
    @MethodSource("noSuchMethod")
    void neverGenerated(int quantity) {
    }

    @TestFactory
    Stream<DynamicTest> dynamic() {
        return Stream.of("red", "blue").map(color -> DynamicTest.dynamicTest(color, () -> { }));
    }

    @Nested
    class WhenEmpty {

        @Test
        @DisplayName("shows a hint")
        void hint() {
        }
    }
}
