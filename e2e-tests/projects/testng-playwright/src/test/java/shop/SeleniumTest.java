package shop;

import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/** 1 failure in a real Chrome, which Selenium finds or downloads. */
public class SeleniumTest {

    private WebDriver driver;

    @BeforeMethod
    public void open() {
        driver = new ChromeDriver(new ChromeOptions().addArguments("--headless=new"));
        driver.get("data:text/html,<h1>Out of stock</h1>");
    }

    @AfterMethod
    public void close() {
        driver.quit();
    }

    @Test
    public void productIsAvailable() {
        Assert.assertEquals(driver.findElement(By.tagName("h1")).getText(), "In stock");
    }
}
