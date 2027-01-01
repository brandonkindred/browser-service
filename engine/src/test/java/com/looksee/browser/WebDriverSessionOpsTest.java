package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

/** Unit tests for {@link AbstractWebDriverSession} shared DriverOps behavior. */
public class WebDriverSessionOpsTest {

  interface MockDriver extends WebDriver, JavascriptExecutor, TakesScreenshot {}

  /** Concrete subclass for testing the abstract base in isolation. */
  static final class TestSession extends AbstractWebDriverSession {
    TestSession(WebDriver driver) {
      super(driver);
      initViewportState();
    }

    @Override
    public DriverScreenshot pageScreenshot(PageScreenshot kind) {
      throw new UnsupportedOperationException();
    }

    @Override
    public DriverScreenshot elementScreenshot(WebElement element) {
      throw new UnsupportedOperationException();
    }
  }

  @Mock private MockDriver driver;
  @Mock private WebElement mockElement;

  private DriverOps session;

  @BeforeEach
  void setUp() {
    MockitoAnnotations.openMocks(this);
    when(driver.executeScript(anyString(), any(Object[].class)))
        .thenAnswer(
            inv -> {
              String script = inv.getArgument(0);
              if (script.contains("innerWidth")) {
                return "1920";
              }
              if (script.contains("innerHeight")) {
                return "1080";
              }
              return null;
            });
    when(driver.executeScript(anyString()))
        .thenAnswer(
            inv -> {
              String script = inv.getArgument(0);
              if (script.contains("innerWidth")) {
                return "1920";
              }
              if (script.contains("innerHeight")) {
                return "1080";
              }
              if (script.contains("pageXOffset")) {
                return "10,20";
              }
              if (script.contains("readyState")) {
                return "complete";
              }
              return null;
            });
    session = new TestSession(driver);
  }

  @Test
  void getDriverReturnsInjectedDriver() {
    assertSame(driver, session.getDriver());
  }

  @Test
  void navigateToLimitsThePageLoadAndDoesNotWaitAgain() {
    WebDriver.Options options = mock(WebDriver.Options.class);
    WebDriver.Timeouts timeouts = mock(WebDriver.Timeouts.class);
    when(driver.manage()).thenReturn(options);
    when(options.timeouts()).thenReturn(timeouts);

    session.navigateTo("http://example.com");

    InOrder order = inOrder(timeouts, driver);
    order.verify(timeouts).pageLoadTimeout(Duration.ofSeconds(30));
    order.verify(driver).get("http://example.com");
    verify(driver, never()).executeScript("return document.readyState");
  }

  @Test
  void navigateToReportsPageLoadTimeout() {
    doThrow(new TimeoutException("slow")).when(driver).get("http://example.com");

    assertThrows(TimeoutException.class, () -> session.navigateTo("http://example.com"));
    verify(driver, never()).executeScript("return document.readyState");
  }

  @Test
  void navigateToStillLoadsWhenTheTimeoutCannotBeSet() {
    when(driver.manage()).thenThrow(new WebDriverException("unsupported"));

    session.navigateTo("http://example.com");

    verify(driver).get("http://example.com");
  }

  @Test
  void closeQuitsDriver() {
    session.close();
    verify(driver).quit();
  }

  @Test
  void closeSwallowsQuitExceptions() {
    doThrow(new org.openqa.selenium.WebDriverException("boom")).when(driver).quit();
    assertDoesNotThrow(() -> session.close());
  }

  @Test
  void closeSwallowsNonWebDriverQuitExceptions() {
    doThrow(new RuntimeException("decorator boom")).when(driver).quit();
    assertDoesNotThrow(() -> session.close());
  }

  @Test
  void findElementByXpath() {
    when(driver.findElement(By.xpath("//div"))).thenReturn(mockElement);
    assertSame(mockElement, session.findElement("//div"));
  }

  @Test
  void getSourceReturnsPageSource() {
    when(driver.getPageSource()).thenReturn("<html/>");
    assertEquals("<html/>", session.getSource());
  }

  @Test
  void scrollToTopExecutesScrollScript() {
    session.scrollToTopOfPage();
    verify(driver).executeScript(contains("scrollTo(0, 0)"));
  }

  @Test
  void getViewportScrollOffsetParsesJsResult() {
    when(driver.executeScript(contains("pageXOffset"))).thenReturn("12,34");
    var point = session.getViewportScrollOffset();
    assertEquals(12, point.getX());
    assertEquals(34, point.getY());
  }

  @Test
  void extractAttributesParsesJsList() {
    List<List<String>> attrs = new ArrayList<>();
    attrs.add(List.of("id", "main"));
    attrs.add(List.of("class", "foo bar"));
    when(driver.executeScript(contains("attributes"), eq(mockElement))).thenReturn(attrs);
    Map<String, String> map = session.extractAttributes(mockElement);
    assertTrue(map.containsKey("id"));
    assertTrue(map.containsKey("class"));
  }
}
