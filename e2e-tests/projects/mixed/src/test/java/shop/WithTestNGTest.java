package shop;

import org.testng.Assert;
import org.testng.annotations.Test;

public class WithTestNGTest {

    @Test
    public void passes() {
    }

    @Test
    public void fails() {
        Assert.fail("No");
    }
}
