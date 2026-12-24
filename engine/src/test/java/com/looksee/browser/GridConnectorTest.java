package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

import com.looksee.browser.config.BrowserStackProperties;
import com.looksee.browser.enums.BrowserType;
import io.appium.java_client.AppiumClientConfig;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.ios.IOSDriver;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedConstruction;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.remote.HttpCommandExecutor;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.remote.http.ClientConfig;

class GridConnectorTest {

  private static final Duration SELENIUM_CONNECT = Duration.ofSeconds(2);
  private static final Duration SELENIUM_READ = Duration.ofSeconds(1);
  private static final Duration APPIUM_CONNECT = Duration.ofSeconds(4);
  private static final Duration APPIUM_READ = Duration.ofSeconds(5);
  private static final Duration BROWSERSTACK_CONNECT = Duration.ofSeconds(6);
  private static final Duration BROWSERSTACK_READ = Duration.ofSeconds(7);

  /** What a factory handed to the driver it constructed. */
  private record Request(ClientConfig config, Capabilities capabilities) {}

  @AfterEach
  void restoreStaticTimeouts() {
    ClientConfig selenium = ClientConfig.defaultConfig();
    BrowserFactory.setClientTimeouts(selenium.connectionTimeout(), selenium.readTimeout());
    AppiumClientConfig appium = AppiumClientConfig.defaultConfig();
    MobileFactory.setClientTimeouts(appium.connectionTimeout(), appium.readTimeout());
  }

  private static BrowserStackProperties browserStackProperties() {
    BrowserStackProperties properties = new BrowserStackProperties();
    properties.setUsername("testuser");
    properties.setAccessKey("testaccesskey");
    properties.setConnectionTimeout((int) BROWSERSTACK_CONNECT.toMillis());
    properties.setReadTimeout((int) BROWSERSTACK_READ.toMillis());
    return properties;
  }

  private static GridConnector.Settings settings(BrowserStackProperties browserStack) {
    return new GridConnector.Settings(
        SELENIUM_CONNECT, SELENIUM_READ, APPIUM_CONNECT, APPIUM_READ, browserStack);
  }

  private static GridConnector local() {
    return new GridConnector(settings(null));
  }

  private static GridConnector browserStack() {
    return new GridConnector(settings(browserStackProperties()));
  }

  private static URL url(String spec) {
    try {
      return URI.create(spec).toURL();
    } catch (MalformedURLException e) {
      throw new IllegalArgumentException(e);
    }
  }

  /** Creates a session with every driver mocked and returns what the driver was built from. */
  private static Request request(GridConnector connector, BrowserType type, URL server)
      throws MalformedURLException {
    List<Object> executorArgs = new ArrayList<>();
    List<Object> driverArgs = new ArrayList<>();

    try (MockedConstruction<HttpCommandExecutor> executors =
            mockConstruction(
                HttpCommandExecutor.class,
                (mock, context) -> executorArgs.addAll(context.arguments()));
        MockedConstruction<RemoteWebDriver> drivers =
            mockConstruction(
                RemoteWebDriver.class,
                (mock, context) -> {
                  driverArgs.addAll(context.arguments());
                  when(mock.manage()).thenReturn(mock(WebDriver.Options.class, RETURNS_DEEP_STUBS));
                });
        MockedConstruction<AndroidDriver> android =
            mockConstruction(
                AndroidDriver.class, (mock, context) -> driverArgs.addAll(context.arguments()));
        MockedConstruction<IOSDriver> ios =
            mockConstruction(
                IOSDriver.class, (mock, context) -> driverArgs.addAll(context.arguments()));
        MockedConstruction<Browser> browsers = mockConstruction(Browser.class);
        MockedConstruction<MobileDevice> devices = mockConstruction(MobileDevice.class)) {
      if (type.isMobile()) {
        assertNotNull(connector.createMobileDevice(type, server));
      } else {
        assertNotNull(connector.createBrowser(type, server));
      }
    }

    // Appium drivers take the config themselves; the others get it through their executor.
    Object config = executorArgs.isEmpty() ? driverArgs.get(0) : executorArgs.get(0);
    return new Request((ClientConfig) config, (Capabilities) driverArgs.get(1));
  }

  private static void assertRequest(
      Request request, URL server, Duration connect, Duration read, String browserName) {
    assertEquals(server.toString(), request.config().baseUrl().toString());
    assertEquals(connect, request.config().connectionTimeout());
    assertEquals(read, request.config().readTimeout());
    assertEquals(browserName, request.capabilities().getBrowserName());
  }

  @ParameterizedTest
  @CsvSource({"CHROME,chrome", "FIREFOX,firefox"})
  void localDesktopDriverUsesTheCallersUrlAndSeleniumTimeouts(BrowserType type, String browserName)
      throws MalformedURLException {
    GridConnector connector = local();
    BrowserFactory.setClientTimeouts(Duration.ofMinutes(9), Duration.ofMinutes(9));

    for (String hub : List.of("http://hub1:4444/wd/hub", "http://hub2:4444/wd/hub")) {
      assertRequest(
          request(connector, type, url(hub)),
          url(hub),
          SELENIUM_CONNECT,
          SELENIUM_READ,
          browserName);
    }
  }

  @ParameterizedTest
  @CsvSource({"ANDROID,Chrome", "IOS,Safari"})
  void localMobileDriverUsesTheCallersUrlAndAppiumTimeouts(BrowserType type, String browserName)
      throws MalformedURLException {
    GridConnector connector = local();
    MobileFactory.setClientTimeouts(Duration.ofMinutes(9), Duration.ofMinutes(9));
    URL server = url("http://appium1:4723/wd/hub");

    assertRequest(
        request(connector, type, server), server, APPIUM_CONNECT, APPIUM_READ, browserName);
  }

  @ParameterizedTest
  @EnumSource(BrowserType.class)
  void browserStackSupportsEveryType(BrowserType type) throws MalformedURLException {
    URL server = url("https://hub-cloud.browserstack.com/wd/hub");

    Request request = request(browserStack(), type, server);

    assertEquals(server.toString(), request.config().baseUrl().toString());
    assertEquals(BROWSERSTACK_CONNECT, request.config().connectionTimeout());
    assertEquals(BROWSERSTACK_READ, request.config().readTimeout());
    assertEquals("testuser", request.capabilities().getCapability("browserstack.user"));
  }

  @ParameterizedTest
  @EnumSource(
      value = BrowserType.class,
      names = {"SAFARI", "IE", "ANDROID", "IOS"})
  void localDesktopSupportsOnlyChromeAndFirefox(BrowserType type) {
    URL server = url("http://localhost:1/wd/hub");

    assertThrows(WebDriverException.class, () -> local().createBrowser(type, server));
  }

  @ParameterizedTest
  @EnumSource(
      value = BrowserType.class,
      names = {"CHROME", "FIREFOX", "SAFARI", "IE"})
  void desktopTypesAreNotMobileDevices(BrowserType type) {
    URL server = url("http://localhost:1/wd/hub");

    for (GridConnector connector : List.of(local(), browserStack())) {
      assertThrows(
          IllegalArgumentException.class, () -> connector.createMobileDevice(type, server));
    }
  }

  @Test
  void missingServerUrlOrTypeIsRejected() {
    URL server = url("http://localhost:1/wd/hub");

    for (GridConnector connector : List.of(local(), browserStack())) {
      assertThrows(
          IllegalArgumentException.class, () -> connector.createBrowser(BrowserType.CHROME, null));
      assertThrows(
          IllegalArgumentException.class,
          () -> connector.createMobileDevice(BrowserType.IOS, null));
      assertThrows(IllegalArgumentException.class, () -> connector.createBrowser(null, server));
      assertThrows(
          IllegalArgumentException.class, () -> connector.createMobileDevice(null, server));
    }
    assertThrows(IllegalArgumentException.class, () -> new GridConnector(null));
  }

  // Port 1 is never listening; docker-compose.yml runs a real grid on 4444.
  @ParameterizedTest
  @EnumSource(BrowserType.class)
  void unreachableServerFails(BrowserType type) {
    URL server = url("http://localhost:1/wd/hub");

    for (GridConnector connector : List.of(local(), browserStack())) {
      Exception failure =
          assertThrows(
              Exception.class,
              () -> {
                if (type.isMobile()) {
                  connector.createMobileDevice(type, server);
                } else {
                  connector.createBrowser(type, server);
                }
              });
      assertTrue(!(failure instanceof NullPointerException), failure.toString());
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = BrowserType.class,
      names = {"CHROME", "FIREFOX"})
  void silentHubFailsAtTheReadTimeout(BrowserType type) throws IOException {
    GridConnector connector = local();
    // Never accepted: the OS completes the handshake, then nothing answers.
    try (ServerSocket silent = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
      URL server = url("http://127.0.0.1:" + silent.getLocalPort() + "/wd/hub");

      long start = System.nanoTime();
      assertTimeoutPreemptively(
          Duration.ofSeconds(20),
          () -> assertThrows(Exception.class, () -> connector.createBrowser(type, server)));
      Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

      assertTrue(elapsed.compareTo(SELENIUM_READ) >= 0, "failed early: " + elapsed);
      assertTrue(elapsed.compareTo(SELENIUM_READ.multipliedBy(3)) < 0, "failed late: " + elapsed);
    }
  }

  @Test
  void laterChangesToTheBrowserStackPropertiesHaveNoEffect() throws MalformedURLException {
    BrowserStackProperties properties = browserStackProperties();
    GridConnector.Settings settings = settings(properties);
    GridConnector connector = new GridConnector(settings);

    properties.setUsername("changed");
    settings.browserStack().setUsername("changed too");

    Request request = request(connector, BrowserType.CHROME, url("http://localhost:1/wd/hub"));
    assertEquals("testuser", request.capabilities().getCapability("browserstack.user"));
    assertEquals("testuser", settings.browserStack().getUsername());
    assertNull(settings(null).browserStack());
  }

  @ParameterizedTest
  @CsvSource({"0", "1", "2", "3"})
  void missingOrNonPositiveTimeoutsAreRejected(int position) {
    for (Duration bad : new Duration[] {null, Duration.ZERO, Duration.ofMillis(-1)}) {
      Duration[] timeouts = {SELENIUM_CONNECT, SELENIUM_READ, APPIUM_CONNECT, APPIUM_READ};
      timeouts[position] = bad;

      assertThrows(
          IllegalArgumentException.class,
          () ->
              new GridConnector.Settings(timeouts[0], timeouts[1], timeouts[2], timeouts[3], null));
    }
  }

  @Test
  void nonPositiveBrowserStackTimeoutsAreRejected() {
    BrowserStackProperties properties = browserStackProperties();
    properties.setReadTimeout(0);

    assertThrows(IllegalArgumentException.class, () -> settings(properties));
  }

  @Test
  void hasNoStaticMutableFields() {
    List<String> mutable =
        Stream.of(GridConnector.class, GridConnector.Settings.class)
            .flatMap(type -> Stream.of(type.getDeclaredFields()))
            .filter(field -> !field.isSynthetic())
            .filter(field -> Modifier.isStatic(field.getModifiers()))
            .filter(field -> !Modifier.isFinal(field.getModifiers()))
            .map(Field::getName)
            .toList();

    assertEquals(List.of(), mutable);
  }
}
