package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CaptureResponse;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.session.CaptureStore;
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
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

class CaptureServiceTest {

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

  private static UrlSafetyValidator blockingValidator(EngineProperties props) {
    DnsResolver stub = host -> new InetAddress[] {InetAddress.getByName("127.0.0.1")};
    return new UrlSafetyValidator(props, new SimpleMeterRegistry(), stub);
  }

  @Test
  void captureDesktopInlineBase64() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(4, 2));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    CaptureResponse resp =
        service.capture(
            new CaptureRequest(
                "https://example.com",
                BrowserType.CHROME,
                ScreenshotStrategy.VIEWPORT,
                PngEncoding.BASE64,
                null,
                null),
            ALICE);

    assertThat(resp.screenshot().imageBase64()).isNotBlank();
    assertThat(resp.screenshot().href()).isNull();
    assertThat(resp.currentUrl()).isEqualTo("https://example.com");
    assertThat(registry.size()).isZero(); // session closed after capture
  }

  @Test
  void captureDesktopBinaryReturnsHref() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(4, 2));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    CaptureResponse resp =
        service.capture(
            new CaptureRequest("https://example.com", BrowserType.CHROME, null, null, null, null),
            ALICE);

    assertThat(resp.screenshot().href()).startsWith("/v1/capture/");
    assertThat(resp.screenshot().imageBase64()).isNull();
  }

  @Test
  void captureIncludesSourceWhenRequested() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    when(browser.getSource()).thenReturn("<html>hi</html>");
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    CaptureResponse resp =
        service.capture(
            new CaptureRequest(
                "https://example.com", BrowserType.CHROME, null, PngEncoding.BASE64, null, true),
            ALICE);

    assertThat(resp.source()).isEqualTo("<html>hi</html>");
  }

  @Test
  void captureWithXpathResolvesElement() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    WebElement element = mock(WebElement.class);
    when(browser.findElement("//h1")).thenReturn(element);
    when(browser.extractAttributes(element)).thenReturn(Map.of("id", "x"));
    when(element.isDisplayed()).thenReturn(true);
    when(element.getRect()).thenReturn(new Rectangle(1, 2, 3, 4));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    CaptureResponse resp =
        service.capture(
            new CaptureRequest(
                "https://example.com", BrowserType.CHROME, null, PngEncoding.BASE64, "//h1", null),
            ALICE);

    assertThat(resp.element()).isNotNull();
    assertThat(resp.element().found()).isTrue();
    assertThat(resp.element().attributes()).containsEntry("id", "x");
  }

  @Test
  void captureWithXpathMissingElementReturnsAbsentElementState() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    when(browser.findElement("//missing")).thenThrow(new NoSuchElementException("nope"));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    CaptureResponse resp =
        service.capture(
            new CaptureRequest(
                "https://example.com",
                BrowserType.CHROME,
                null,
                PngEncoding.BASE64,
                "//missing",
                null),
            ALICE);

    assertThat(resp.element().found()).isFalse();
  }

  @Test
  void captureMobileUsesMobileDevice() throws Exception {
    MobileDevice device = mock(MobileDevice.class);
    MockScreenshots.dispatch(device);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(device.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    when(drivers.create(BrowserType.ANDROID))
        .thenReturn(DriverFactory.StartedDriver.unleased(device));

    CaptureResponse resp =
        service.capture(
            new CaptureRequest(
                "https://example.com", BrowserType.ANDROID, null, PngEncoding.BASE64, null, null),
            ALICE);
    assertThat(resp).isNotNull();
    verify(device).navigateTo("https://example.com");
  }

  @Test
  void captureRejectedBySsrfGuardSkipsPermitAndDriver() {
    EngineProperties props = props();
    CaptureService guarded =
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
            new NavigationPolicy(blockingValidator(props)),
            renderer(),
            new SessionExecutor(store, registry, locks, new SeleniumGuard()),
            mock(BrowserSessionTracker.class));

    assertThatThrownBy(
            () ->
                guarded.capture(
                    new CaptureRequest(
                        "http://internal.example", BrowserType.CHROME, null, null, null, null),
                    ALICE))
        .isInstanceOf(SsrfBlockedException.class);
    assertThat(registry.availablePermits()).isEqualTo(5);
    org.mockito.Mockito.verifyNoInteractions(drivers);
  }

  @Test
  void captureDriverFailureReleasesPermit() {
    when(drivers.create(BrowserType.CHROME)).thenThrow(new UpstreamUnavailableException("nope"));

    assertThatThrownBy(
            () ->
                service.capture(
                    new CaptureRequest(
                        "https://example.com", BrowserType.CHROME, null, null, null, null),
                    ALICE))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertThat(registry.availablePermits()).isEqualTo(5);
  }

  @Test
  void fetchScreenshotReadsFromCache() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    CaptureResponse resp =
        service.capture(
            new CaptureRequest("https://example.com", BrowserType.CHROME, null, null, null, null),
            ALICE);
    java.util.UUID id =
        java.util.UUID.fromString(
            resp.screenshot()
                .href()
                .substring(
                    "/v1/capture/".length(),
                    resp.screenshot().href().length() - "/screenshot".length()));

    CaptureStore.CaptureEntry entry = service.fetchScreenshot(id, ALICE);
    assertThat(entry.pngBytes()).isNotEmpty();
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
