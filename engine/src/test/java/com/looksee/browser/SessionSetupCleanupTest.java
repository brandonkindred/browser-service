package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.config.BrowserStackProperties;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.ios.IOSDriver;
import java.net.URI;
import java.net.URL;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedConstruction;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.remote.RemoteWebDriver;

/** A setup failure after the remote session exists must quit the driver. */
class SessionSetupCleanupTest {

  private static final URL HUB = url("http://localhost:1/wd/hub");

  private static URL url(String spec) {
    try {
      return URI.create(spec).toURL();
    } catch (java.net.MalformedURLException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static BrowserStackProperties props() {
    BrowserStackProperties props = new BrowserStackProperties();
    props.setUsername("user");
    props.setAccessKey("key");
    return props;
  }

  private static Arguments setup(
      String name, Class<? extends RemoteWebDriver> driverType, Executable create) {
    return Arguments.of(Named.of(name, driverType), create);
  }

  static Stream<Arguments> sessionCreators() {
    return Stream.of(
        setup("chrome", RemoteWebDriver.class, () -> BrowserFactory.createBrowser("chrome", HUB)),
        setup(
            "firefox maximize",
            RemoteWebDriver.class,
            () -> BrowserFactory.createDriver("firefox", HUB)),
        setup("chrome constructor", RemoteWebDriver.class, () -> new Browser("chrome", HUB)),
        setup(
            "browserstack desktop",
            RemoteWebDriver.class,
            () -> BrowserFactory.createBrowserStackBrowser("chrome", HUB, props())),
        setup(
            "android", AndroidDriver.class, () -> MobileFactory.createMobileDevice("android", HUB)),
        setup("ios", IOSDriver.class, () -> MobileFactory.createMobileDevice("ios", HUB)),
        setup("android constructor", AndroidDriver.class, () -> new MobileDevice("android", HUB)),
        setup(
            "browserstack android",
            RemoteWebDriver.class,
            () -> MobileFactory.createBrowserStackMobileDevice("android", HUB, props())),
        setup(
            "browserstack ios",
            RemoteWebDriver.class,
            () -> MobileFactory.createBrowserStackMobileDevice("ios", HUB, props())));
  }

  /** Makes both setup steps (maximize and viewport measurement) throw {@code failure}. */
  private static void failSetup(RemoteWebDriver driver, RuntimeException failure) {
    when(driver.manage()).thenThrow(failure);
    when(driver.executeScript(anyString())).thenThrow(failure);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("sessionCreators")
  void setupFailureQuitsDriver(Class<? extends RemoteWebDriver> driverType, Executable create) {
    WebDriverException failure = new WebDriverException("setup failed");

    try (MockedConstruction<? extends RemoteWebDriver> drivers =
        mockConstruction(driverType, (driver, context) -> failSetup(driver, failure))) {
      assertSame(failure, assertThrows(WebDriverException.class, create));

      assertEquals(1, drivers.constructed().size());
      verify(drivers.constructed().get(0)).quit();
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("sessionCreators")
  void originalFailureIsReportedWhenQuitFails(
      Class<? extends RemoteWebDriver> driverType, Executable create) {
    WebDriverException failure = new WebDriverException("setup failed");
    WebDriverException quitFailure = new WebDriverException("quit failed");

    try (MockedConstruction<? extends RemoteWebDriver> drivers =
        mockConstruction(
            driverType,
            (driver, context) -> {
              failSetup(driver, failure);
              doThrow(quitFailure).when(driver).quit();
            })) {
      assertSame(failure, assertThrows(WebDriverException.class, create));

      assertArrayEquals(new Throwable[] {quitFailure}, failure.getSuppressed());
    }
  }
}
