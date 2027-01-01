package shop;

import org.testng.Assert;
import org.testng.annotations.Test;

/** Kills the test process right after a failure. Its name keeps it out of normal runs. */
public class Crash {

    @Test(priority = 1)
    public void failsJustBefore() {
        Assert.fail("Saved before the crash");
    }

    @Test(priority = 2)
    public void crashes() {
        Runtime.getRuntime().halt(1);
    }
}
