package shop;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import io.github.reporting.junit.ScreenshotOnFailure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;

/** Base class that opens a browser before each test and closes it afterwards. */
@ExtendWith(ScreenshotOnFailure.class)
abstract class BrowserTest {

    private Playwright playwright;
    Page page;

    @BeforeEach
    void open() {
        playwright = Playwright.create();
        page = newPage("<h1>Shop</h1>");
    }

    @AfterEach
    void close() {
        playwright.close();
    }

    Page newPage(String html) {
        Page opened = playwright.chromium().launch().newPage();
        opened.setContent(html);
        return opened;
    }
}
