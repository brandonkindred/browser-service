package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.GridConnector;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.config.SeleniumCredentials;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.GridExhaustedException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.MalformedURLException;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.WebDriverException;

class GridConnectorDriverFactoryTest {

  private static final String HUB = "https://hub.browserstack.com/wd/hub";

  private final GridConnector connector = mock(GridConnector.class);
  private final Browser browser = mock(Browser.class);
  private final MobileDevice device = mock(MobileDevice.class);
  private final List<String> servers = Collections.synchronizedList(new ArrayList<>());

  @BeforeEach
  void recordServers() throws MalformedURLException {
    when(connector.createBrowser(any(), any()))
        .thenAnswer(
            call -> {
              servers.add(call.<URL>getArgument(1).toString());
              return browser;
            });
    when(connector.createMobileDevice(any(), any()))
        .thenAnswer(
            call -> {
              servers.add(call.<URL>getArgument(1).toString());
              return device;
            });
  }

  private static EngineProperties props(
      String seleniumUrls, String appiumUrls, boolean browserStack, String hubUrl) {
    return new EngineProperties(
        new EngineProperties.SessionProps(300, 1800, 20, 5000),
        new EngineProperties.SeleniumProps(seleniumUrls, 1000, 1000),
        new EngineProperties.AppiumProps(appiumUrls, 1000, 1000),
        new EngineProperties.BrowserStackProps(
            browserStack,
            hubUrl,
            "u",
            "k",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            true,
            false,
            true,
            1000,
            1000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 16777216),
        new EngineProperties.SecurityProps(List.of()));
  }

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private GridConnectorDriverFactory factory(String seleniumUrls, String appiumUrls) {
    return factory(connector, props(seleniumUrls, appiumUrls, false, HUB), 100);
  }

  private GridConnectorDriverFactory factory(
      GridConnector grid, EngineProperties props, int capacity) {
    return new GridConnectorDriverFactory(grid, props, new GridPool(props, capacity, meters));
  }

  private double leases() {
    return meters.find(GridPool.LEASES_GAUGE).gauges().stream().mapToDouble(Gauge::value).sum();
  }

  @Test
  void desktopBrowsersGoToTheLeastLoadedSeleniumUrl() {
    var factory = factory(" http://a:4444/wd/hub , http://b:4444/wd/hub ", "");

    assertThat(factory.createDesktop(BrowserType.CHROME).browser()).isSameAs(browser);
    factory.createDesktop(BrowserType.FIREFOX);
    factory.createDesktop(BrowserType.CHROME);

    assertThat(servers)
        .containsExactly("http://a:4444/wd/hub", "http://b:4444/wd/hub", "http://a:4444/wd/hub");
  }

  @Test
  void mobileTakesItsOwnTurnsOnTheAppiumUrls() {
    var factory = factory("http://s:4444/wd/hub", "http://a:4723/wd/hub,http://b:4723/wd/hub");

    factory.createDesktop(BrowserType.CHROME);
    assertThat(factory.createMobile(BrowserType.ANDROID)).isSameAs(device);
    factory.createMobile(BrowserType.IOS);

    assertThat(servers)
        .containsExactly("http://s:4444/wd/hub", "http://a:4723/wd/hub", "http://b:4723/wd/hub");
  }

  @Test
  void releasingTheDesktopFreesItsLease() {
    var factory = factory("http://a:4444/wd/hub", "");

    var desktop = factory.createDesktop(BrowserType.CHROME);
    assertThat(leases()).isEqualTo(1);
    desktop.release();
    desktop.release();

    assertThat(leases()).isZero();
  }

  @Test
  void fullPoolIsGridExhaustedRatherThanUpstreamUnavailable() {
    var factory = factory(connector, props("http://a:4444/wd/hub", "", false, HUB), 1);
    factory.createDesktop(BrowserType.CHROME);

    assertThatThrownBy(() -> factory.createDesktop(BrowserType.CHROME))
        .isInstanceOf(GridExhaustedException.class);
    assertThat(leases()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(classes = {WebDriverException.class, AssertionError.class})
  void failedDesktopCreateLeavesNoLease(Class<? extends Throwable> failure)
      throws MalformedURLException {
    doThrow(mock(failure)).when(connector).createBrowser(any(), any());
    var factory = factory("http://a:4444/wd/hub", "");

    assertThatThrownBy(() -> factory.createDesktop(BrowserType.CHROME))
        .isInstanceOf(UpstreamUnavailableException.class);

    assertThat(leases()).isZero();
  }

  @Test
  void mobileTakesNoSeleniumLease() {
    var factory = factory(connector, props("http://s:4444", "http://a:4723", false, HUB), 1);
    factory.createDesktop(BrowserType.CHROME);

    factory.createMobile(BrowserType.ANDROID);

    assertThat(leases()).isEqualTo(1);
  }

  @Test
  void concurrentCreatesAreSpreadEvenly() throws InterruptedException {
    var factory = factory("http://a:4444/wd/hub,http://b:4444/wd/hub", "");

    try (var pool = Executors.newFixedThreadPool(8)) {
      pool.invokeAll(
          IntStream.range(0, 200)
              .mapToObj(i -> Executors.callable(() -> factory.createDesktop(BrowserType.CHROME), 0))
              .toList());
    }

    assertThat(servers).filteredOn("http://a:4444/wd/hub"::equals).hasSize(100);
    assertThat(servers).filteredOn("http://b:4444/wd/hub"::equals).hasSize(100);
  }

  @ParameterizedTest
  @EnumSource(BrowserType.class)
  void browserStackSendsEveryTypeToItsHub(BrowserType type) {
    var factory =
        factory(connector, props("http://s:4444/wd/hub", "http://a:4723/wd/hub", true, HUB), 1);

    if (type.isMobile()) {
      factory.createMobile(type);
    } else {
      factory.createDesktop(type);
    }

    assertThat(servers).containsExactly(HUB);
    assertThat(leases()).isZero();
  }

  @Test
  void browserStackWithoutHubUrlUsesTheConfiguredServers() {
    var factory =
        factory(connector, props("http://s:4444/wd/hub", "http://a:4723/wd/hub", true, " "), 1);

    factory.createDesktop(BrowserType.CHROME);
    factory.createMobile(BrowserType.IOS);

    assertThat(servers).containsExactly("http://s:4444/wd/hub", "http://a:4723/wd/hub");
  }

  @Test
  void noConfiguredServersIsUpstreamUnavailable() {
    var factory = factory("", "");

    assertThatThrownBy(() -> factory.createDesktop(BrowserType.CHROME))
        .isInstanceOf(UpstreamUnavailableException.class)
        .hasMessageContaining("browserservice.selenium.urls");
    assertThatThrownBy(() -> factory.createMobile(BrowserType.ANDROID))
        .isInstanceOf(UpstreamUnavailableException.class)
        .hasMessageContaining("browserservice.appium.urls");
    verifyNoInteractions(connector);
  }

  @Test
  void malformedServerUrlIsUpstreamUnavailable() {
    var factory = factory("not a url", "");

    assertThatThrownBy(() -> factory.createDesktop(BrowserType.CHROME))
        .isInstanceOf(UpstreamUnavailableException.class)
        .hasCauseInstanceOf(MalformedURLException.class);
    assertThat(leases()).isZero();
  }

  @ParameterizedTest
  @EnumSource(
      value = BrowserType.class,
      names = {"SAFARI", "IE"})
  void unsupportedDesktopTypeIsUpstreamUnavailableWithoutHostDetails(BrowserType type) {
    Duration timeout = Duration.ofSeconds(1);
    var factory =
        factory(
            new GridConnector(
                new GridConnector.Settings(
                    timeout, timeout, timeout, timeout, null, SeleniumCredentials.none())),
            props("http://localhost:1/wd/hub", "", false, ""),
            1);

    assertThatThrownBy(() -> factory.createDesktop(type))
        .isInstanceOf(UpstreamUnavailableException.class)
        .hasCauseInstanceOf(WebDriverException.class)
        .hasMessage(
            "could not allocate desktop session: Unsupported browser type: " + type.toString());
    assertThat(leases()).isZero();
  }
}
