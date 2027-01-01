package shop;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;

/** 2 tests passed: the same method in two objects. */
public class BrowserFactoryTest {

    @DataProvider
    public static Object[][] browsers() {
        return new Object[][] {{"Chrome"}, {"Firefox"}};
    }

    @Factory(dataProvider = "browsers")
    public BrowserFactoryTest(String browser) {
    }

    @Test
    public void opens() {
    }
}
