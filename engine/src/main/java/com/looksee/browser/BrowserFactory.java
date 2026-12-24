package com.looksee.browser;

import com.looksee.browser.config.BrowserStackProperties;
import com.looksee.browser.config.SeleniumCredentials;
import com.looksee.browser.utils.Args;
import java.net.MalformedURLException;
import java.net.URL;
import java.time.Duration;
import java.util.Optional;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.ImmutableCapabilities;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.remote.DesiredCapabilities;
import org.openqa.selenium.remote.HttpCommandExecutor;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.remote.UnreachableBrowserException;
import org.openqa.selenium.remote.http.ClientConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Factory for creating WebDriver instances and Browser objects. Encapsulates browser-specific
 * configuration and driver creation logic.
 */
public final class BrowserFactory {

  private static Logger log = LoggerFactory.getLogger(BrowserFactory.class);

  /** Selenium's own defaults until {@link #setClientTimeouts} is called. */
  private static volatile ClientConfig baseConfig = ClientConfig.defaultConfig();

  private BrowserFactory() {
    // Utility class — prevent instantiation
  }

  /**
   * Creates a WebDriver instance for the specified browser type.
   *
   * @param browserType the browser type ("chrome", "firefox")
   * @param hubUrl the URL of the Selenium hub node
   * @return the created WebDriver
   * @throws MalformedURLException if the URL is malformed
   * @throws UnreachableBrowserException if the browser is unreachable
   * @throws WebDriverException if an error occurs while creating the driver
   *     <p>precondition: browserType != null precondition: hubUrl != null
   */
  public static WebDriver createDriver(String browserType, URL hubUrl)
      throws MalformedURLException, UnreachableBrowserException, WebDriverException {
    return createDriver(browserType, hubUrl, baseConfig);
  }

  private static WebDriver createDriver(String browserType, URL hubUrl, ClientConfig base)
      throws WebDriverException {
    Args.notEmpty(browserType, "browserType");
    Args.notNull(hubUrl, "hubUrl");

    if ("chrome".equals(browserType)) {
      return openChrome(hubUrl, base);
    } else if ("firefox".equals(browserType)) {
      return openFirefox(hubUrl, base);
    }

    throw new WebDriverException("Unsupported browser type: " + browserType);
  }

  /**
   * Creates a fully configured Browser instance.
   *
   * @param browserType the browser type ("chrome", "firefox")
   * @param hubUrl the URL of the Selenium hub node
   * @return the created Browser
   * @throws MalformedURLException if the URL is malformed
   *     <p>precondition: browserType != null precondition: hubUrl != null
   */
  public static Browser createBrowser(String browserType, URL hubUrl) throws MalformedURLException {
    return createBrowser(browserType, hubUrl, baseConfig);
  }

  /** As {@link #createBrowser(String, URL)}, with the client configuration of the caller. */
  static Browser createBrowser(String browserType, URL hubUrl, ClientConfig base) {
    Args.notEmpty(browserType, "browserType");
    Args.notNull(hubUrl, "hubUrl");

    WebDriver driver = createDriver(browserType, hubUrl, base);
    return SessionSetup.quitOnFailure(driver, () -> new Browser(driver, browserType));
  }

  /**
   * Opens a new Chrome browser window with headless configuration.
   *
   * @param hub_node_url the url of the selenium hub node
   * @return Chrome web driver
   * @throws MalformedURLException if the url is malformed
   * @throws UnreachableBrowserException if the browser is unreachable
   * @throws WebDriverException if an error occurs while opening the browser
   *     <p>precondition: hub_node_url != null
   */
  public static WebDriver openWithChrome(URL hub_node_url)
      throws MalformedURLException, UnreachableBrowserException, WebDriverException {
    Args.notNull(hub_node_url, "hub_node_url");

    return openChrome(hub_node_url, baseConfig);
  }

  private static WebDriver openChrome(URL hub_node_url, ClientConfig base) {

    ChromeOptions chrome_options = new ChromeOptions();
    chrome_options.addArguments("user-agent=LookseeBot");
    chrome_options.addArguments("window-size=1920,1080");
    chrome_options.addArguments("--remote-allow-origins=*");
    chrome_options.addArguments("--headless=new");

    log.debug("Requesting chrome remote driver from hub");
    RemoteWebDriver driver = newRemoteDriver(hub_node_url, chrome_options, base);

    return driver;
  }

  /**
   * Sets the HTTP timeouts of Chrome and Firefox drivers created from now on. The read timeout
   * limits each WebDriver command, including the one that creates the session.
   *
   * @param connectTimeout how long to wait for a connection to the hub
   * @param readTimeout how long to wait for the hub to answer a command
   * @throws IllegalArgumentException if either timeout is not positive
   */
  public static void setClientTimeouts(Duration connectTimeout, Duration readTimeout) {
    requirePositive("Selenium", connectTimeout, readTimeout);
    baseConfig =
        ClientConfig.defaultConfig().connectionTimeout(connectTimeout).readTimeout(readTimeout);
  }

  static void requirePositive(String client, Duration connectTimeout, Duration readTimeout) {
    if (!connectTimeout.isPositive() || !readTimeout.isPositive()) {
      throw new IllegalArgumentException(
          client
              + " timeouts must be positive: connect "
              + connectTimeout
              + ", read "
              + readTimeout);
    }
  }

  /**
   * The HTTP client configuration for BrowserStack desktop and mobile drivers. Credentials travel
   * in the capabilities, so none are added here.
   *
   * @param properties supplies the connect and read timeouts
   * @return a configuration with no hub URL set
   * @throws IllegalArgumentException if either timeout is not positive
   */
  public static ClientConfig browserStackClientConfig(BrowserStackProperties properties) {
    Duration connectTimeout = Duration.ofMillis(properties.getConnectionTimeout());
    Duration readTimeout = Duration.ofMillis(properties.getReadTimeout());
    requirePositive("BrowserStack", connectTimeout, readTimeout);
    return ClientConfig.defaultConfig().connectionTimeout(connectTimeout).readTimeout(readTimeout);
  }

  static RemoteWebDriver newBrowserStackDriver(
      URL hub, Capabilities capabilities, BrowserStackProperties properties) {
    ClientConfig config = browserStackClientConfig(properties).baseUrl(hub);
    return new RemoteWebDriver(new HttpCommandExecutor(config), capabilities);
  }

  /**
   * The HTTP client configuration for a hub, sending its credential (if any) with every command.
   */
  static ClientConfig clientConfig(URL hub) {
    return clientConfig(hub, baseConfig);
  }

  static ClientConfig clientConfig(URL hub, ClientConfig base) {
    ClientConfig config = base.baseUrl(hub);
    Optional<String> authorization = SeleniumCredentials.authorizationFor(hub);
    if (authorization.isEmpty()) {
      return config;
    }
    return config.withFilter(
        next ->
            request -> {
              request.setHeader("Authorization", authorization.get());
              return next.execute(request);
            });
  }

  private static RemoteWebDriver newRemoteDriver(
      URL hub, Capabilities capabilities, ClientConfig base) {
    return new RemoteWebDriver(new HttpCommandExecutor(clientConfig(hub, base)), capabilities);
  }

  /**
   * Opens a new Firefox browser window.
   *
   * @param hub_node_url the url of the selenium hub node
   * @return Firefox web driver
   * @throws MalformedURLException if the url is malformed
   *     <p>precondition: hub_node_url != null
   */
  public static WebDriver openWithFirefox(URL hub_node_url)
      throws MalformedURLException, UnreachableBrowserException {
    Args.notNull(hub_node_url, "hub_node_url");

    return openFirefox(hub_node_url, baseConfig);
  }

  private static WebDriver openFirefox(URL hub_node_url, ClientConfig base) {
    ImmutableCapabilities capabilities = new ImmutableCapabilities("browserName", "firefox");

    RemoteWebDriver driver = newRemoteDriver(hub_node_url, capabilities, base);
    return SessionSetup.quitOnFailure(
        driver,
        () -> {
          driver.manage().window().maximize();
          return driver;
        });
  }

  /**
   * Creates a fully configured Browser instance using BrowserStack.
   *
   * @param browserType the browser type ("chrome", "firefox")
   * @param hubUrl the BrowserStack hub URL
   * @param properties the BrowserStack configuration properties
   * @return the created Browser
   * @throws MalformedURLException if the URL is malformed
   *     <p>precondition: browserType != null precondition: hubUrl != null precondition: properties
   *     != null
   */
  public static Browser createBrowserStackBrowser(
      String browserType, URL hubUrl, BrowserStackProperties properties)
      throws MalformedURLException {
    Args.notEmpty(browserType, "browserType");
    Args.notNull(hubUrl, "hubUrl");
    Args.notNull(properties, "properties");

    WebDriver driver = createBrowserStackDriver(browserType, hubUrl, properties);
    return SessionSetup.quitOnFailure(driver, () -> new Browser(driver, browserType));
  }

  /**
   * Creates a RemoteWebDriver configured for BrowserStack. Credentials are passed via capabilities
   * rather than embedded in the URL. Headless mode is omitted since BrowserStack manages the
   * display environment.
   */
  private static WebDriver createBrowserStackDriver(
      String browserType, URL hubUrl, BrowserStackProperties properties) {
    DesiredCapabilities caps = new DesiredCapabilities();

    // BrowserStack credentials
    caps.setCapability("browserstack.user", properties.getUsername());
    caps.setCapability("browserstack.key", properties.getAccessKey());

    // BrowserStack settings
    caps.setCapability("browserstack.debug", String.valueOf(properties.isDebug()));
    caps.setCapability("browserstack.local", String.valueOf(properties.isLocal()));

    // Optional capabilities
    if (properties.getOs() != null) {
      caps.setCapability("os", properties.getOs());
    }
    if (properties.getOsVersion() != null) {
      caps.setCapability("os_version", properties.getOsVersion());
    }
    if (properties.getBrowserVersion() != null) {
      caps.setCapability("browser_version", properties.getBrowserVersion());
    }
    if (properties.getProject() != null) {
      caps.setCapability("project", properties.getProject());
    }
    if (properties.getBuild() != null) {
      caps.setCapability("build", properties.getBuild());
    }
    if (properties.getName() != null) {
      caps.setCapability("name", properties.getName());
    }

    // Browser-specific configuration
    String browser = properties.getBrowser() != null ? properties.getBrowser() : browserType;
    caps.setCapability("browser", capitalize(browser));

    if ("chrome".equalsIgnoreCase(browserType)) {
      ChromeOptions chromeOptions = new ChromeOptions();
      chromeOptions.addArguments("user-agent=LookseeBot");
      chromeOptions.addArguments("window-size=1920,1080");
      chromeOptions.addArguments("--remote-allow-origins=*");
      // Headless mode is omitted — BrowserStack manages the display environment
      caps.setCapability(ChromeOptions.CAPABILITY, chromeOptions);
    }

    log.debug("Creating BrowserStack RemoteWebDriver for browser: {}", browser);
    return newBrowserStackDriver(hubUrl, caps, properties);
  }

  private static String capitalize(String str) {
    if (str == null || str.isEmpty()) {
      return str;
    }
    return str.substring(0, 1).toUpperCase() + str.substring(1).toLowerCase();
  }
}
