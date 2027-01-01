package shop;

import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** 1 failed configuration method and 2 skipped tests. */
public class BrokenSetupTest {

    @BeforeClass
    public void connect() {
        throw new IllegalStateException("No database");
    }

    @Test
    public void first() {
    }

    @Test
    public void second() {
    }
}
