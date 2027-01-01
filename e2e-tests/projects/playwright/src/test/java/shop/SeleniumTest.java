package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.reporting.junit.ScreenshotOnFailure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;

/** 1 failure in a real Chrome, which Selenium finds or downloads. */
@ExtendWith(ScreenshotOnFailure.class)
class SeleniumTest {

    private WebDriver driver;

    @BeforeEach
    void open() {
        driver = new ChromeDriver(new ChromeOptions().addArguments("--headless=new"));
        driver.get("data:text/html,<h1>Out of stock</h1>");
    }

    @AfterEach
    void close() {
        driver.quit();
    }

    @Test
    void productIsAvailable() {
        assertEquals("In stock", driver.findElement(By.tagName("h1")).getText());
    }
}
