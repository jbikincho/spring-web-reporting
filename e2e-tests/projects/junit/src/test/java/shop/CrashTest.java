package shop;

import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Kills the test process right after a failure, like an out-of-memory error or a stopped CI job. */
@EnabledIfSystemProperty(named = "crash", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CrashTest {

    @Test
    @Order(1)
    void failsJustBefore() {
        fail("Saved before the crash");
    }

    @Test
    @Order(2)
    void crashes() {
        Runtime.getRuntime().halt(1);
    }
}
