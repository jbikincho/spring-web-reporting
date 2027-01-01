package shop;

import java.nio.file.Files;
import java.nio.file.Path;

import org.testng.Assert;
import org.testng.IRetryAnalyzer;
import org.testng.ITestResult;
import org.testng.Reporter;
import org.testng.SkipException;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.CustomAttribute;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

/** 16 tests: 10 passed (2 of them on retry), 3 failed and 3 skipped. */
public class CartTest {

    private static int flakyCalls;
    private static int userCalls;
    private static int manyCalls;

    public static class Once implements IRetryAnalyzer {
        private int retries;

        @Override
        public boolean retry(ITestResult result) {
            return retries++ < 1;
        }
    }

    /** Has no toString(), so its text is different every time. */
    static class User {
    }

    @BeforeMethod
    public void openCart() {
    }

    @Test(groups = {"smoke", "cart"}, description = "One item can be added",
            attributes = @CustomAttribute(name = "owner", values = {"team-a", "team-b"}))
    public void addsItem() {
        Reporter.log("Adding an item");
        Reporter.log("Added");
    }

    @Test
    public void totalIsWrong() throws Exception {
        Path picture = Files.write(Files.createTempFile("total", ".png"), new byte[] {1, 2, 3});
        Reporter.getCurrentTestResult().setAttribute("screenshot", picture);
        Reporter.getCurrentTestResult().setAttribute("browser", "none");
        Assert.assertEquals(157, 118, "Cart total");
    }

    @Test(retryAnalyzer = Once.class)
    public void flaky() {
        Assert.assertEquals(++flakyCalls, 2);
    }

    @Test(retryAnalyzer = Once.class)
    public void alwaysFails() {
        Assert.fail("No");
    }

    @DataProvider
    public Object[][] payments() {
        return new Object[][] {{"card", 1}, {null, 2}, {"card", 1}};
    }

    @Test(dataProvider = "payments")
    public void pay(String method, int amount) {
    }

    @DataProvider
    public Object[][] users() {
        return new Object[][] {{new User()}, {new User()}};
    }

    @Test(dataProvider = "users", retryAnalyzer = Once.class)
    public void logIn(User user) {
        Assert.assertNotEquals(++userCalls, 1);
    }

    @Test(invocationCount = 3, successPercentage = 60)
    public void mostlyWorks() {
        Assert.assertNotEquals(++manyCalls, 2);
    }

    @Test
    public void onlyInStaging() {
        throw new SkipException("Not in staging");
    }

    @Test(dependsOnMethods = "totalIsWrong")
    public void afterTotal() {
    }

    @DataProvider
    public Object[][] broken() {
        throw new IllegalStateException("No test data");
    }

    @Test(dataProvider = "broken")
    public void neverGenerated(String data) {
    }

    @Test(timeOut = 200)
    public void tooSlow() throws InterruptedException {
        Thread.sleep(10_000);
    }

    /** TestNG leaves disabled tests out of its own report too. */
    @Test(enabled = false)
    public void disabled() {
    }
}
