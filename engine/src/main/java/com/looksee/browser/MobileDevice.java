package com.looksee.browser;

import com.looksee.browser.enums.MobileAction;
import com.looksee.browser.utils.Args;
import java.io.IOException;
import java.net.URL;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

/**
 * Manages an Appium mobile device session and provides mobile-only methods for interacting with
 * mobile browsers (screenshots). This is the mobile counterpart of {@link Browser}, allowing Appium
 * to evolve independently from Selenium. Shared navigation, scrolling, and DOM inspection logic
 * lives on {@link AbstractWebDriverSession}.
 *
 * <p>Uses native Appium/WebDriver screenshot capabilities instead of Shutterbug/AShot (which are
 * desktop-only). Does not support mouse actions since mobile devices use touch interactions.
 *
 * <p><b>Class Invariants:</b>
 *
 * <ul>
 *   <li>invariant: platformName is not null after parameterized construction
 *   <li>invariant: driver is not null after parameterized construction
 *   <li>invariant: viewportSize is not null after parameterized construction
 *   <li>invariant: scrollOffsetY >= 0
 *   <li>invariant: scrollOffsetX >= 0
 * </ul>
 */
@NoArgsConstructor
@Getter
@Setter
public class MobileDevice extends AbstractWebDriverSession implements TouchDriver {

  private String platformName;

  /**
   * Constructor for {@link MobileDevice} that dispatches to {@link MobileFactory} for driver
   * creation.
   *
   * @param platformType the mobile platform ("android", "ios")
   * @param serverUrl the URL of the Appium server
   *     <p>precondition: platformType != null precondition: serverUrl != null
   */
  public MobileDevice(String platformType, URL serverUrl) {
    Args.notEmpty(platformType, "platformType");
    Args.notNull(serverUrl, "serverUrl");

    this.setPlatformName(platformType);
    WebDriver driver = MobileFactory.createDriver(platformType, serverUrl);
    this.bindDriver(driver);
    SessionSetup.quitOnFailure(
        driver,
        () -> {
          initViewportState();
          return this;
        });
  }

  /**
   * Constructor for {@link MobileDevice} that accepts a pre-built WebDriver.
   *
   * @param driver the WebDriver instance (AndroidDriver or IOSDriver)
   * @param platformName the platform name ("android", "ios")
   *     <p>precondition: driver != null precondition: platformName != null
   */
  public MobileDevice(WebDriver driver, String platformName) {
    super(Args.notNull(driver, "driver"));
    Args.notEmpty(platformName, "platformName");
    initViewportState();
    this.setPlatformName(platformName);
  }

  // ==================== Touch ====================

  /**
   * Performs a touch action on an element.
   *
   * @param element the element to act on
   * @param input the text to type, used with {@link MobileAction#SEND_KEYS}
   * @param action the action to perform
   * @throws MissingInputException if the action needs input and there is none
   * @throws org.openqa.selenium.WebDriverException if the action cannot be performed
   *     <p>precondition: element != null precondition: action != null
   */
  @Override
  public void performTouch(WebElement element, String input, MobileAction action) {
    new MobileActionFactory(getDriver()).execAction(element, input, action);
  }

  // ==================== Screenshots ====================

  /**
   * Takes a viewport screenshot using the native Appium screenshot capability.
   *
   * @return PNG bytes of the viewport with their dimensions; no bitmap decode or re-encode
   * @throws IOException if the driver returns no screenshot data
   */
  public ScreenshotPng getViewportScreenshot() throws IOException {
    return Browser.toScreenshotPng(
        ((TakesScreenshot) getDriver()).getScreenshotAs(OutputType.BYTES));
  }

  /**
   * Takes a full-page screenshot. On mobile, this falls back to a viewport screenshot since
   * Shutterbug/AShot are not compatible with Appium drivers.
   *
   * @return the viewport screenshot
   * @throws IOException if an error occurs while getting the screenshot
   */
  public ScreenshotPng getFullPageScreenshot() throws IOException {
    return getViewportScreenshot();
  }

  /**
   * Takes a screenshot of a specific WebElement using Appium's native element screenshot
   * capability.
   *
   * @param element the element to capture
   * @return the screenshot
   * @throws IOException if an error occurs while getting the screenshot
   *     <p>precondition: element != null
   */
  public ScreenshotPng getElementScreenshot(WebElement element) throws IOException {
    Args.notNull(element, "element");
    return Browser.toScreenshotPng(element.getScreenshotAs(OutputType.BYTES));
  }

  /** Appium cannot stitch, so every {@code kind} means the viewport. */
  @Override
  public DriverScreenshot pageScreenshot(PageScreenshot kind) {
    return new DriverScreenshot.Png(this::getViewportScreenshot);
  }

  @Override
  public DriverScreenshot elementScreenshot(WebElement element) {
    return new DriverScreenshot.Png(() -> getElementScreenshot(element));
  }
}
