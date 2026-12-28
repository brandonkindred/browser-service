package com.looksee.browser;

import com.looksee.browser.config.BrowserStackProperties;
import com.looksee.browser.config.SeleniumCredentials;
import com.looksee.browser.enums.BrowserType;
import com.looksee.browser.utils.Args;
import io.appium.java_client.AppiumClientConfig;
import java.net.MalformedURLException;
import java.net.URL;
import java.time.Duration;
import org.openqa.selenium.remote.http.ClientConfig;

/**
 * Creates desktop and mobile sessions on the server the caller chooses, either directly (Selenium
 * and Appium) or through BrowserStack. Instances are immutable, so one can be shared between
 * threads.
 *
 * <p>The HTTP timeouts and Selenium hub credentials come from the {@link Settings}.
 */
public final class GridConnector {

  private final ClientConfig seleniumConfig;
  private final AppiumClientConfig appiumConfig;
  private final BrowserStackProperties browserStack;
  private final SeleniumCredentials seleniumCredentials;

  /**
   * What a connector is built from.
   *
   * @param seleniumConnectTimeout how long to wait for a connection to a Selenium hub
   * @param seleniumReadTimeout how long to wait for a hub to answer a command
   * @param appiumConnectTimeout how long to wait for a connection to an Appium server
   * @param appiumReadTimeout how long to wait for an Appium server to answer a command
   * @param browserStack the BrowserStack configuration, which also holds its timeouts; null to
   *     connect to Selenium and Appium directly. Copied, so later changes have no effect.
   * @param seleniumCredentials what to authenticate to Selenium hubs with; {@link
   *     SeleniumCredentials#none()} if they need nothing
   */
  public record Settings(
      Duration seleniumConnectTimeout,
      Duration seleniumReadTimeout,
      Duration appiumConnectTimeout,
      Duration appiumReadTimeout,
      BrowserStackProperties browserStack,
      SeleniumCredentials seleniumCredentials) {

    /**
     * Validates the arguments and copies the BrowserStack configuration.
     *
     * @throws IllegalArgumentException if a timeout is missing or not positive, or if the
     *     credentials are missing
     */
    public Settings {
      BrowserFactory.requirePositive(
          "Selenium",
          Args.notNull(seleniumConnectTimeout, "seleniumConnectTimeout"),
          Args.notNull(seleniumReadTimeout, "seleniumReadTimeout"));
      BrowserFactory.requirePositive(
          "Appium",
          Args.notNull(appiumConnectTimeout, "appiumConnectTimeout"),
          Args.notNull(appiumReadTimeout, "appiumReadTimeout"));
      Args.notNull(seleniumCredentials, "seleniumCredentials");
      if (browserStack != null) {
        browserStack = new BrowserStackProperties(browserStack);
        BrowserFactory.browserStackClientConfig(browserStack);
      }
    }

    /** A copy of the BrowserStack configuration, or null if BrowserStack is not used. */
    @Override
    public BrowserStackProperties browserStack() {
      return browserStack == null ? null : new BrowserStackProperties(browserStack);
    }
  }

  /**
   * Creates a connector.
   *
   * @param settings the timeouts and, optionally, the BrowserStack configuration
   *     <p>precondition: settings != null
   */
  public GridConnector(Settings settings) {
    Args.notNull(settings, "settings");

    seleniumConfig =
        ClientConfig.defaultConfig()
            .connectionTimeout(settings.seleniumConnectTimeout())
            .readTimeout(settings.seleniumReadTimeout());
    appiumConfig =
        AppiumClientConfig.defaultConfig()
            .connectionTimeout(settings.appiumConnectTimeout())
            .readTimeout(settings.appiumReadTimeout());
    browserStack = settings.browserStack();
    seleniumCredentials = settings.seleniumCredentials();
  }

  /**
   * Creates a desktop browser session.
   *
   * @param type the browser; without BrowserStack only chrome and firefox are supported
   * @param serverUrl the Selenium or BrowserStack hub to use, verbatim
   * @return the browser
   * @throws MalformedURLException if the URL is malformed
   * @throws org.openqa.selenium.WebDriverException if the session cannot be created or the browser
   *     type is unsupported
   *     <p>precondition: type != null precondition: serverUrl != null
   */
  public Browser createBrowser(BrowserType type, URL serverUrl) throws MalformedURLException {
    Args.notNull(type, "type");
    Args.notNull(serverUrl, "serverUrl");

    if (browserStack == null) {
      return BrowserFactory.createBrowser(
          type.toString(), serverUrl, seleniumConfig, seleniumCredentials);
    }
    return BrowserFactory.createBrowserStackBrowser(type.toString(), serverUrl, browserStack);
  }

  /**
   * Creates a mobile device session.
   *
   * @param type the mobile platform (android, ios)
   * @param serverUrl the Appium server or BrowserStack hub to use, verbatim
   * @return the device
   * @throws IllegalArgumentException if {@code type} is not a mobile type
   * @throws org.openqa.selenium.WebDriverException if the session cannot be created
   *     <p>precondition: type != null precondition: serverUrl != null
   */
  public MobileDevice createMobileDevice(BrowserType type, URL serverUrl) {
    Args.notNull(type, "type");
    Args.notNull(serverUrl, "serverUrl");
    if (!type.isMobile()) {
      throw new IllegalArgumentException("browser must be a mobile type: " + type);
    }

    if (browserStack == null) {
      return MobileFactory.createMobileDevice(type.toString(), serverUrl, appiumConfig);
    }
    return MobileFactory.createBrowserStackMobileDevice(type.toString(), serverUrl, browserStack);
  }
}
