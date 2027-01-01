package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 3 failures: {@code @BeforeEach} fails when the browser is already open. */
class SetupFailsTest extends BrowserTest {

    @BeforeEach
    void logIn() {
        assertEquals("Welcome", page.locator("h1").innerText());
    }

    @Test
    void afterLogin() {
    }

    @ParameterizedTest
    @ValueSource(strings = {"card", "cash"})
    void payAfterLogin(String method) {
    }
}
