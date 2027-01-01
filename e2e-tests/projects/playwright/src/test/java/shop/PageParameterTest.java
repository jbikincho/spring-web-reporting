package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.junit.UsePlaywright;
import io.github.reporting.junit.ScreenshotOnFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** The browser comes as a parameter from Playwright's own JUnit support. */
@UsePlaywright
@ExtendWith(ScreenshotOnFailure.class)
class PageParameterTest {

    @Test
    void cartIsEmpty(Page page) {
        page.setContent("<h1>1 item</h1>");
        assertEquals("Empty", page.locator("h1").innerText());
    }
}
