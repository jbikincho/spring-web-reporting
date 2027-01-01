package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 1 passed, 2 failures. */
class SeveralTest extends BrowserTest {

    private Page admin;

    @Test
    void twoBrowsers() {
        admin = newPage("<h1>Admin</h1>");
        assertEquals("Shop", admin.locator("h1").innerText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Shop", "Basket"})
    void heading(String expected) {
        assertEquals(expected, page.locator("h1").innerText());
    }
}
