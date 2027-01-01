package shop;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/** The browser is in a field, and is closed after each test. Nothing here mentions screenshots. */
public class PageTest {

    private Playwright playwright;
    private Page page;

    @BeforeMethod
    public void open() {
        playwright = Playwright.create();
        page = playwright.chromium().launch().newPage();
        page.setContent("<h1>Payment declined</h1>");
    }

    @AfterMethod
    public void close() {
        playwright.close();
    }

    @Test
    public void paymentIsAccepted() {
        Assert.assertEquals(page.locator("h1").innerText(), "Thank you");
    }

    @Test
    public void headingIsShown() {
        Assert.assertEquals(page.locator("h1").innerText(), "Payment declined");
    }
}
