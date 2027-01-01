package com.looksee.browser;

import com.assertthat.selenium_shutterbug.core.Capture;
import com.assertthat.selenium_shutterbug.core.Shutterbug;
import com.looksee.browser.enums.Action;
import com.looksee.browser.utils.Args;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.openqa.selenium.Alert;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoAlertPresentException;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.Point;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Actions;
import ru.yandex.qatools.ashot.AShot;
import ru.yandex.qatools.ashot.shooting.ShootingStrategies;

/**
 * Manages a Selenium browser session and provides desktop-only methods for interacting with the
 * browser (screenshots, mouse, alerts, GDPR/Drift removers). Shared navigation, scrolling, and DOM
 * inspection logic lives on {@link AbstractWebDriverSession}.
 *
 * <p>For static utility operations, see:
 *
 * <ul>
 *   <li>{@link BrowserFactory} — WebDriver and Browser creation
 * </ul>
 *
 * <p><b>Class Invariants:</b>
 *
 * <ul>
 *   <li>invariant: browserName is not null after parameterized construction
 *   <li>invariant: driver is not null after parameterized construction
 *   <li>invariant: viewportSize is not null after parameterized construction
 *   <li>invariant: scrollOffsetY >= 0
 *   <li>invariant: scrollOffsetX >= 0
 * </ul>
 */
@NoArgsConstructor
@Getter
@Setter
public class Browser extends AbstractWebDriverSession implements DesktopDriver {

  private String browserName;

  /**
   * Constructor for {@link Browser} that dispatches to {@link BrowserFactory} for driver creation.
   *
   * @param browser the name of the browser to use (chrome, firefox)
   * @param hub_node_url the url of the selenium hub node
   * @throws MalformedURLException if the url is malformed
   *     <p>precondition: hub_node_url != null precondition: browser != null
   */
  public Browser(String browser, URL hub_node_url) throws MalformedURLException {
    Args.notEmpty(browser, "browser");
    Args.notNull(hub_node_url, "hub_node_url");

    this.setBrowserName(browser);
    WebDriver driver = BrowserFactory.createDriver(browser, hub_node_url);
    this.bindDriver(driver);
    SessionSetup.quitOnFailure(
        driver,
        () -> {
          initViewportState();
          return this;
        });
  }

  /**
   * Constructor for {@link Browser} that accepts a pre-built WebDriver.
   *
   * @param driver the WebDriver instance
   * @param browserName the name of the browser
   *     <p>precondition: driver != null precondition: browserName != null
   */
  public Browser(WebDriver driver, String browserName) {
    super(Args.notNull(driver, "driver"));
    Args.notEmpty(browserName, "browserName");
    initViewportState();
    this.setBrowserName(browserName);
  }

  // ==================== Screenshots ====================

  /**
   * Takes a viewport-only screenshot.
   *
   * @return PNG bytes of the viewport with their dimensions; no bitmap decode or re-encode
   * @throws IOException if the driver returns no screenshot data
   *     <p>precondition: driver != null
   */
  public ScreenshotPng getViewportScreenshot() throws IOException {
    return toScreenshotPng(((TakesScreenshot) getDriver()).getScreenshotAs(OutputType.BYTES));
  }

  static ScreenshotPng toScreenshotPng(byte[] bytes) throws IOException {
    if (bytes == null || bytes.length == 0) {
      throw new IOException("Driver returned an empty screenshot");
    }
    return ScreenshotPng.from(bytes);
  }

  /**
   * Takes a full-page screenshot using Shutterbug (basic scroll capture).
   *
   * @return BufferedImage of the full page
   * @throws IOException if an error occurs while getting the screenshot
   */
  public BufferedImage getFullPageScreenshot() throws IOException {
    return Shutterbug.shootPage(getDriver(), Capture.FULL_SCROLL).getImage();
  }

  /**
   * Takes a full-page screenshot using AShot with viewport pasting strategy.
   *
   * @return the full page screenshot
   * @throws IOException if an error occurs while getting the screenshot
   */
  public BufferedImage getFullPageScreenshotAshot() throws IOException {
    ru.yandex.qatools.ashot.Screenshot screenshot =
        new AShot()
            .shootingStrategy(ShootingStrategies.viewportPasting(1000))
            .takeScreenshot(getDriver());
    return screenshot.getImage();
  }

  /**
   * Takes a full-page screenshot using Shutterbug with scroll pause. Works best in Chrome.
   *
   * @return the full page screenshot
   * @throws IOException if an error occurs while getting the screenshot
   */
  public BufferedImage getFullPageScreenshotShutterbug() throws IOException {
    return Shutterbug.shootPage(getDriver(), Capture.FULL, 1000, true).getImage();
  }

  /**
   * Takes a screenshot of a specific WebElement.
   *
   * @param element the element to get a screenshot of
   * @return the screenshot
   * @throws Exception if an error occurs while getting the screenshot
   *     <p>precondition: element != null
   */
  public BufferedImage getElementScreenshot(WebElement element) throws Exception {
    Args.notNull(element, "element");
    return Shutterbug.shootElementVerticallyCentered(getDriver(), element).getImage();
  }

  @Override
  public DriverScreenshot pageScreenshot(PageScreenshot kind) {
    return switch (kind) {
      case VIEWPORT -> new DriverScreenshot.Png(this::getViewportScreenshot);
      case FULL_PAGE_SHUTTERBUG -> new DriverScreenshot.Bitmap(this::getFullPageScreenshot);
      case FULL_PAGE_ASHOT -> new DriverScreenshot.Bitmap(this::getFullPageScreenshotAshot);
      case FULL_PAGE_SHUTTERBUG_PAUSED ->
          new DriverScreenshot.Bitmap(this::getFullPageScreenshotShutterbug);
    };
  }

  @Override
  // getElementScreenshot declares Exception; DriverScreenshot only lets an IOException out.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  public DriverScreenshot elementScreenshot(WebElement element) {
    return new DriverScreenshot.Bitmap(
        () -> {
          try {
            return getElementScreenshot(element);
          } catch (IOException | RuntimeException e) {
            throw e;
          } catch (Exception e) {
            throw new IOException(e.getMessage(), e);
          }
        });
  }

  // ==================== DOM Manipulation ====================

  /** Remove Drift.com chat app widget from the DOM. */
  @Override
  public void removeDriftChat() {
    ((JavascriptExecutor) getDriver())
        .executeScript(
            "var element=document.getElementById(\"drift-frame-chat\");if(typeof(element)!='undefined' && element != null){document.getElementById(\"drift-frame-chat\").remove();document.getElementById(\"drift-frame-controller\").remove();}");
  }

  /** Remove GDPR modal by id "gdprModal". */
  @Override
  public void removeGDPRmodals() {
    ((JavascriptExecutor) getDriver())
        .executeScript(
            "var element=document.getElementById(\"gdprModal\");if(typeof(element)!='undefined' && element != null){element.remove();}	");
  }

  /** Remove GDPR element by id "gdpr". */
  @Override
  public void removeGDPR() {
    ((JavascriptExecutor) getDriver())
        .executeScript(
            "var element=document.getElementById(\"gdpr\");if(typeof(element)!='undefined' && element != null){element.remove();} ");
  }

  // ==================== Scrolling ====================

  /**
   * Scrolls to an element using xpath navigation hints. Elements whose xpath contains "nav" or
   * starts with "//body/header" scroll to the top of the page; all others are centered in the
   * viewport.
   *
   * @param xpath the xpath of the element to scroll to
   * @param elem the element to scroll to
   *     <p>precondition: xpath != null precondition: elem != null
   */
  public void scrollToElement(String xpath, WebElement elem) {
    Args.notEmpty(xpath, "xpath");
    Args.notNull(elem, "elem");

    if (xpath.contains("nav") || xpath.startsWith("//body/header")) {
      scrollToTopOfPage();
      return;
    }

    scrollToElement(elem);
  }

  // ==================== Mouse & Alerts ====================

  /**
   * Performs a pointer or keyboard action on an element.
   *
   * @param element the element to act on
   * @param input the text to type, used with {@link Action#SEND_KEYS}
   * @param action the action to perform
   * @throws MissingInputException if the action needs input and there is none
   * @throws org.openqa.selenium.WebDriverException if the action cannot be performed
   *     <p>precondition: element != null precondition: action != null
   */
  @Override
  public void performAction(WebElement element, String input, Action action) {
    new ActionFactory(getDriver()).execAction(element, input, action);
  }

  /**
   * Moves the mouse out of the frame to a non-interactive position. The move is relative to where
   * the pointer is now.
   *
   * @throws org.openqa.selenium.interactions.MoveTargetOutOfBoundsException if the target is
   *     outside the viewport
   * @throws org.openqa.selenium.WebDriverException if the driver cannot move the mouse
   */
  @Override
  public void moveMouseOutOfFrame() {
    new Actions(getDriver())
        .moveByOffset(-(getViewportSize().getWidth() / 3), -(getViewportSize().getHeight() / 3))
        .build()
        .perform();
  }

  /**
   * Moves the mouse by the offset given as a point, relative to where the pointer is now.
   *
   * @param point the offset to move the mouse by
   * @throws org.openqa.selenium.interactions.MoveTargetOutOfBoundsException if the target is
   *     outside the viewport
   * @throws org.openqa.selenium.WebDriverException if the driver cannot move the mouse
   *     <p>precondition: point != null
   */
  @Override
  public void moveMouseToNonInteractive(Point point) {
    Args.notNull(point, "point");
    new Actions(getDriver()).moveByOffset(point.getX(), point.getY()).build().perform();
  }

  /**
   * Checks if an alert is present.
   *
   * @return {@link Alert} if present, otherwise {@code null}
   */
  public Alert isAlertPresent() {
    try {
      return getDriver().switchTo().alert();
    } catch (NoAlertPresentException Ex) {
      return null;
    }
  }
}
