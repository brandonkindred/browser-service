package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockConstruction;

import com.looksee.browser.config.BrowserStackProperties;
import io.appium.java_client.AppiumClientConfig;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.ios.IOSDriver;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import org.openqa.selenium.remote.DesiredCapabilities;
import org.openqa.selenium.remote.HttpCommandExecutor;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.remote.http.ClientConfig;

/** Timeouts of Appium and BrowserStack drivers. */
class MobileTimeoutTest {

  private static final Duration CONNECT = Duration.ofSeconds(2);
  private static final Duration READ = Duration.ofSeconds(1);

  @FunctionalInterface
  private interface DriverRequest {
    void send(URL url) throws IOException;
  }

  private static BrowserStackProperties browserStackProperties() {
    BrowserStackProperties properties = new BrowserStackProperties();
    properties.setUsername("user");
    properties.setAccessKey("key");
    properties.setConnectionTimeout((int) CONNECT.toMillis());
    properties.setReadTimeout((int) READ.toMillis());
    return properties;
  }

  @Test
  void configuredTimeoutsReachTheBrowserStackClient() {
    ClientConfig config = BrowserFactory.browserStackClientConfig(browserStackProperties());

    assertEquals(CONNECT, config.connectionTimeout());
    assertEquals(READ, config.readTimeout());
  }

  @Test
  void defaultReadTimeoutAllowsForDeviceStartUp() {
    assertEquals(180_000, new BrowserStackProperties().getReadTimeout());
  }

  @ParameterizedTest
  @ValueSource(strings = {"chrome", "firefox", "android", "ios"})
  void browserStackDriversAreBuiltWithTheConfiguredTimeouts(String type) throws IOException {
    URL url = new URL("http://127.0.0.1:4444/wd/hub");
    List<Object> arguments = new ArrayList<>();

    try (MockedConstruction<HttpCommandExecutor> executors =
            mockConstruction(
                HttpCommandExecutor.class,
                (mock, context) -> arguments.addAll(context.arguments()));
        MockedConstruction<RemoteWebDriver> drivers = mockConstruction(RemoteWebDriver.class);
        MockedConstruction<Browser> browsers = mockConstruction(Browser.class);
        MockedConstruction<MobileDevice> devices = mockConstruction(MobileDevice.class)) {
      if ("android".equals(type) || "ios".equals(type)) {
        MobileFactory.createBrowserStackMobileDevice(type, url, browserStackProperties());
      } else {
        BrowserFactory.createBrowserStackBrowser(type, url, browserStackProperties());
      }
    }

    assertTimeouts((ClientConfig) arguments.get(0));
  }

  // The silent-server tests send their own W3C capabilities: Selenium rejects the ones the
  // factories build for these drivers before it sends anything.

  @ParameterizedTest
  @ValueSource(strings = {"android", "ios"})
  void silentAppiumServerFailsAtTheReadTimeout(String platform) throws IOException {
    AppiumClientConfig timeouts =
        AppiumClientConfig.defaultConfig().connectionTimeout(CONNECT).readTimeout(READ);
    DesiredCapabilities caps = new DesiredCapabilities();
    caps.setCapability("platformName", platform);

    assertFailsAtTheReadTimeout(
        url -> {
          if ("ios".equals(platform)) {
            new IOSDriver(timeouts.baseUrl(url), caps);
          } else {
            new AndroidDriver(timeouts.baseUrl(url), caps);
          }
        });
  }

  @Test
  void silentBrowserStackHubFailsAtTheReadTimeout() throws IOException {
    DesiredCapabilities caps = new DesiredCapabilities();
    caps.setCapability("browserName", "chrome");

    assertFailsAtTheReadTimeout(
        url -> BrowserFactory.newBrowserStackDriver(url, caps, browserStackProperties()));
  }

  @ParameterizedTest
  @CsvSource({"0,1000", "1000,0", "-1,1000"})
  void nonPositiveTimeoutsAreRejected(int connectMs, int readMs) {
    BrowserStackProperties properties = new BrowserStackProperties();
    properties.setConnectionTimeout(connectMs);
    properties.setReadTimeout(readMs);

    assertThrows(
        IllegalArgumentException.class, () -> BrowserFactory.browserStackClientConfig(properties));
  }

  private static void assertTimeouts(ClientConfig config) {
    assertEquals(CONNECT, config.connectionTimeout());
    assertEquals(READ, config.readTimeout());
  }

  private static void assertFailsAtTheReadTimeout(DriverRequest request) throws IOException {
    // Never accepted: the OS completes the handshake, then nothing answers.
    try (ServerSocket silent = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
      URL url = new URL("http://127.0.0.1:" + silent.getLocalPort() + "/wd/hub");

      long start = System.nanoTime();
      Exception failure =
          assertTimeoutPreemptively(
              Duration.ofSeconds(20), () -> assertThrows(Exception.class, () -> request.send(url)));
      Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

      assertTrue(causedByTimeout(failure), "not a timeout: " + failure);
      assertTrue(elapsed.compareTo(READ) >= 0, "failed early: " + elapsed);
      assertTrue(elapsed.compareTo(READ.multipliedBy(3)) < 0, "failed late: " + elapsed);
    }
  }

  private static boolean causedByTimeout(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof TimeoutException) {
        return true;
      }
    }
    return false;
  }
}
