package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 2 failures: {@code @AfterEach} fails while the browser is still open. */
class CleanupFailsTest extends BrowserTest {

    @AfterEach
    void logOut() {
        assertEquals("Goodbye", page.locator("h1").innerText());
    }

    @Test
    void onlyCleanupFails() {
    }

    @Test
    void testAndCleanupFail() {
        fail("The test itself");
    }
}
