package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.testsupport.MockScreenshots;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetAddress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;

class CaptureServiceMoreTest {

  private final SessionStore store = new InMemorySessionStore();

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  private SessionRegistry registry;
  private SessionLocks locks;
  private DriverFactory drivers;
  private CaptureScreenshotCache cache;
  private CaptureService service;

  @BeforeEach
  void setUp() {
    EngineProperties props = props();
    registry = TestSessions.registry(props);
    locks = new SessionLocks(props, store);
    drivers = mock(DriverFactory.class);
    cache = new CaptureScreenshotCache(props, 1 << 20, new SimpleMeterRegistry());
    service =
        new CaptureService(
            new SessionLauncher(
                new SessionLifecycle(store, registry, TestSessions.noEvents()),
                registry,
                drivers,
                org.mockito.Mockito.mock(GridPool.class),
                props),
            new SessionLifecycle(store, registry, TestSessions.noEvents()),
            store,
            cache,
            new NavigationPolicy(permissiveValidator(props)),
            renderer(),
            new SessionExecutor(store, registry, locks, new SeleniumGuard()),
            mock(BrowserSessionTracker.class));
  }

  private static ScreenshotRenderer renderer() {
    return new ScreenshotRenderer(new SimpleMeterRegistry());
  }

  private static UrlSafetyValidator permissiveValidator(EngineProperties props) {
    DnsResolver stub = host -> new InetAddress[] {InetAddress.getByName("8.8.8.8")};
    return new UrlSafetyValidator(props, new SimpleMeterRegistry(), stub);
  }

  @Test
  void captureRuntimeFromNavigatePropagatesAfterCleanup() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    doThrow(new RuntimeException("boom")).when(browser).navigateTo("https://example.com");
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    assertThatThrownBy(
            () ->
                service.capture(
                    new CaptureRequest(
                        "https://example.com", BrowserType.CHROME, null, null, null, null),
                    ALICE))
        .isInstanceOf(RuntimeException.class);

    // Permit released after the capture session was cleaned up.
    assertThat(registry.size()).isZero();
    assertThat(registry.availablePermits()).isEqualTo(5);
  }

  @Test
  void capturePageLoadTimeoutPropagatesAfterOneWait() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    doThrow(new TimeoutException("slow")).when(browser).navigateTo("https://example.com");
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    assertThatThrownBy(
            () ->
                service.capture(
                    new CaptureRequest(
                        "https://example.com", BrowserType.CHROME, null, null, null, null),
                    ALICE))
        .isInstanceOf(TimeoutException.class);

    verify(browser, never()).waitForPageToLoad();
    assertThat(registry.size()).isZero();
    assertThat(registry.availablePermits()).isEqualTo(5);
  }

  @Test
  void captureIoFromScreenshotMapsToUpstreamUnavailable() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenThrow(new java.io.IOException("disk"));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    assertThatThrownBy(
            () ->
                service.capture(
                    new CaptureRequest(
                        "https://example.com",
                        BrowserType.CHROME,
                        null,
                        PngEncoding.BASE64,
                        null,
                        null),
                    ALICE))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertThat(registry.size()).isZero();
  }

  @Test
  void captureWithEmptyXpathSkipsElementLookup() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    var resp =
        service.capture(
            new CaptureRequest(
                "https://example.com", BrowserType.CHROME, null, PngEncoding.BASE64, "", null),
            ALICE);
    assertThat(resp.element()).isNull();
  }

  private static EngineProperties props() {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, 5, 5000),
        new EngineProperties.SeleniumProps("", 0, 0),
        new EngineProperties.AppiumProps("", 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
