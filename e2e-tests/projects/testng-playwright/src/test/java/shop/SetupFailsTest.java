package shop;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/** The browser is in a ThreadLocal, and the login before the test fails. */
public class SetupFailsTest {

    private static final ThreadLocal<Page> PAGE = new ThreadLocal<>();
    private Playwright playwright;

    @BeforeMethod
    public void logIn() {
        playwright = Playwright.create();
        PAGE.set(playwright.chromium().launch().newPage());
        PAGE.get().setContent("<h1>Wrong password</h1>");
        Assert.assertEquals(PAGE.get().locator("h1").innerText(), "Welcome");
    }

    @AfterMethod(alwaysRun = true)
    public void close() {
        playwright.close();
    }

    @Test
    public void afterLogin() {
    }
}
