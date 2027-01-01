package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import io.github.reporting.junit.ScreenshotOnFailure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** The browser is in a field, and is closed after each test. */
@ExtendWith(ScreenshotOnFailure.class)
class PageFieldTest {

    private Playwright playwright;
    private Page page;

    @BeforeEach
    void open() {
        playwright = Playwright.create();
        page = playwright.chromium().launch().newPage();
        page.setContent("<h1>Payment declined</h1>");
    }

    @AfterEach
    void close() {
        playwright.close();
    }

    @Test
    void paymentIsAccepted() {
        assertEquals("Thank you", page.locator("h1").innerText());
    }

    @Test
    void headingIsShown() {
        assertEquals("Payment declined", page.locator("h1").innerText());
    }
}
