package shop;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BrokenSetupTest {

    @BeforeAll
    static void connect() {
        throw new IllegalStateException("No database");
    }

    @Test
    void neverStarts() {
    }
}
