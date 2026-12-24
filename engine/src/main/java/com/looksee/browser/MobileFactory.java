package com.looksee.browser;

import com.looksee.browser.config.BrowserStackProperties;
import com.looksee.browser.utils.Args;
import io.appium.java_client.AppiumClientConfig;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.ios.IOSDriver;
import java.net.URL;
import java.time.Duration;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.remote.DesiredCapabilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Factory for creating Appium-based mobile WebDriver instances and MobileDevice objects.
 * Encapsulates mobile-specific configuration and driver creation logic.
 *
 * <p>This class is the mobile counterpart of {@link BrowserFactory} and allows Appium to evolve
 * independently from Selenium.
 */
public final class MobileFactory {

  private static Logger log = LoggerFactory.getLogger(MobileFactory.class);

  /** The Appium client's own defaults until {@link #setClientTimeouts} is called. */
  private static volatile AppiumClientConfig baseConfig = AppiumClientConfig.defaultConfig();

  private MobileFactory() {
    // Utility class — prevent instantiation
  }

  /**
   * Sets the HTTP timeouts of Appium drivers created from now on. The read timeout limits each
   * command, including the one that creates the session, so it must allow for device start-up.
   * BrowserStack drivers take their timeouts from {@link BrowserStackProperties} instead.
   *
   * @param connectTimeout how long to wait for a connection to the Appium server
   * @param readTimeout how long to wait for the server to answer a command
   * @throws IllegalArgumentException if either timeout is not positive
   */
  public static void setClientTimeouts(Duration connectTimeout, Duration readTimeout) {
    BrowserFactory.requirePositive("Appium", connectTimeout, readTimeout);
    baseConfig =
        AppiumClientConfig.defaultConfig()
            .connectionTimeout(connectTimeout)
            .readTimeout(readTimeout);
  }

  /** The HTTP client configuration for an Appium server. */
  static AppiumClientConfig clientConfig(URL server) {
    return baseConfig.baseUrl(server);
  }

  /**
   * Creates a WebDriver instance for the specified mobile platform.
   *
   * @param platformType the mobile platform type ("android", "ios")
   * @param serverUrl the URL of the Appium server
   * @return the created WebDriver
   * @throws WebDriverException if an error occurs or the platform is unsupported
   *     <p>precondition: platformType != null precondition: serverUrl != null
   */
  @SuppressWarnings("rawtypes")
  public static WebDriver createDriver(String platformType, URL serverUrl)
      throws WebDriverException {
    return createDriver(platformType, serverUrl, baseConfig);
  }

  private static WebDriver createDriver(
      String platformType, URL serverUrl, AppiumClientConfig base) {
    Args.notEmpty(platformType, "platformType");
    Args.notNull(serverUrl, "serverUrl");

    switch (platformType.toLowerCase()) {
      case "android":
        return openAndroid(serverUrl, base);
      case "ios":
        return openIos(serverUrl, base);
      default:
        throw new WebDriverException("Unsupported mobile platform type: " + platformType);
    }
  }

  /**
   * Creates a fully configured MobileDevice instance.
   *
   * @param platformType the mobile platform type ("android", "ios")
   * @param serverUrl the URL of the Appium server
   * @return the created MobileDevice
   *     <p>precondition: platformType != null precondition: serverUrl != null
   */
  public static MobileDevice createMobileDevice(String platformType, URL serverUrl) {
    return createMobileDevice(platformType, serverUrl, baseConfig);
  }

  /** As {@link #createMobileDevice(String, URL)}, with the client configuration of the caller. */
  static MobileDevice createMobileDevice(
      String platformType, URL serverUrl, AppiumClientConfig base) {
    Args.notEmpty(platformType, "platformType");
    Args.notNull(serverUrl, "serverUrl");

    WebDriver driver = createDriver(platformType, serverUrl, base);
    return SessionSetup.quitOnFailure(driver, () -> new MobileDevice(driver, platformType));
  }

  /**
   * Opens a new Android mobile web session via Appium using UiAutomator2 and Chrome.
   *
   * @param appiumUrl the URL of the Appium server
   * @return Android web driver
   * @throws WebDriverException if an error occurs while creating the driver
   *     <p>precondition: appiumUrl != null
   */
  @SuppressWarnings("rawtypes")
  public static WebDriver openWithAndroid(URL appiumUrl) throws WebDriverException {
    Args.notNull(appiumUrl, "appiumUrl");

    return openAndroid(appiumUrl, baseConfig);
  }

  private static WebDriver openAndroid(URL appiumUrl, AppiumClientConfig base) {

    DesiredCapabilities caps = new DesiredCapabilities();
    caps.setCapability("platformName", "Android");
    caps.setCapability("automationName", "UiAutomator2");
    caps.setCapability("browserName", "Chrome");
    caps.setCapability("deviceName", "Android Emulator");

    log.debug("Requesting Android driver from Appium server");
    return new AndroidDriver(base.baseUrl(appiumUrl), caps);
  }

  /**
   * Opens a new iOS mobile web session via Appium using XCUITest and Safari.
   *
   * @param appiumUrl the URL of the Appium server
   * @return iOS web driver
   * @throws WebDriverException if an error occurs while creating the driver
   *     <p>precondition: appiumUrl != null
   */
  @SuppressWarnings("rawtypes")
  public static WebDriver openWithIOS(URL appiumUrl) throws WebDriverException {
    Args.notNull(appiumUrl, "appiumUrl");

    return openIos(appiumUrl, baseConfig);
  }

  private static WebDriver openIos(URL appiumUrl, AppiumClientConfig base) {

    DesiredCapabilities caps = new DesiredCapabilities();
    caps.setCapability("platformName", "iOS");
    caps.setCapability("automationName", "XCUITest");
    caps.setCapability("browserName", "Safari");
    caps.setCapability("deviceName", "iPhone Simulator");

    log.debug("Requesting iOS driver from Appium server");
    return new IOSDriver(base.baseUrl(appiumUrl), caps);
  }

  /**
   * Creates a fully configured MobileDevice instance using BrowserStack. BrowserStack runs Appium
   * tests on real devices in the cloud.
   *
   * @param platformType the mobile platform type ("android", "ios")
   * @param hubUrl the BrowserStack hub URL
   * @param properties the BrowserStack configuration properties
   * @return the created MobileDevice
   *     <p>precondition: platformType != null precondition: hubUrl != null precondition: properties
   *     != null
   */
  public static MobileDevice createBrowserStackMobileDevice(
      String platformType, URL hubUrl, BrowserStackProperties properties) {
    Args.notEmpty(platformType, "platformType");
    Args.notNull(hubUrl, "hubUrl");
    Args.notNull(properties, "properties");

    WebDriver driver = createBrowserStackMobileDriver(platformType, hubUrl, properties);
    return SessionSetup.quitOnFailure(driver, () -> new MobileDevice(driver, platformType));
  }

  /**
   * Creates a RemoteWebDriver configured for BrowserStack mobile testing. Uses RemoteWebDriver (not
   * AndroidDriver/IOSDriver) since BrowserStack handles the Appium server-side; the client just
   * needs to send capabilities.
   */
  private static WebDriver createBrowserStackMobileDriver(
      String platformType, URL hubUrl, BrowserStackProperties properties) {
    DesiredCapabilities caps = new DesiredCapabilities();

    // BrowserStack credentials
    caps.setCapability("browserstack.user", properties.getUsername());
    caps.setCapability("browserstack.key", properties.getAccessKey());

    // BrowserStack settings
    caps.setCapability("browserstack.debug", String.valueOf(properties.isDebug()));
    caps.setCapability("browserstack.local", String.valueOf(properties.isLocal()));
    caps.setCapability("realMobile", String.valueOf(properties.isRealMobile()));

    // Platform-specific capabilities
    switch (platformType.toLowerCase()) {
      case "android":
        caps.setCapability("platformName", "Android");
        caps.setCapability("browserName", "Chrome");
        caps.setCapability(
            "device",
            properties.getDeviceName() != null ? properties.getDeviceName() : "Samsung Galaxy S23");
        break;
      case "ios":
        caps.setCapability("platformName", "iOS");
        caps.setCapability("browserName", "Safari");
        caps.setCapability(
            "device",
            properties.getDeviceName() != null ? properties.getDeviceName() : "iPhone 15");
        break;
      default:
        throw new WebDriverException("Unsupported mobile platform type: " + platformType);
    }

    // OS version if specified
    if (properties.getOsVersion() != null) {
      caps.setCapability("os_version", properties.getOsVersion());
    }

    // Optional capabilities
    if (properties.getProject() != null) {
      caps.setCapability("project", properties.getProject());
    }
    if (properties.getBuild() != null) {
      caps.setCapability("build", properties.getBuild());
    }
    if (properties.getName() != null) {
      caps.setCapability("name", properties.getName());
    }

    log.debug("Creating BrowserStack mobile RemoteWebDriver for platform: {}", platformType);
    return BrowserFactory.newBrowserStackDriver(hubUrl, caps, properties);
  }
}
