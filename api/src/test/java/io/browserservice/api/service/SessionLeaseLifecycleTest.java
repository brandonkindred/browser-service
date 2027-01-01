package io.browserservice.api.service;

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
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CreateSessionRequest;
import io.browserservice.api.error.GridExhaustedException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.session.GridConnectorDriverFactory;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionReaper;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.testsupport.MockScreenshots;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;

/**
 * Follows the Selenium lease of a {@code /v1} browser down every path that ends it, with the real
 * pool, factory, registry and services; only the grid and the database are mocked.
 */
class SessionLeaseLifecycleTest {

  private final SessionStore store = new InMemorySessionStore();

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  private final GridConnector connector = mock(GridConnector.class);
  private final BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
  private final Browser browser = mock(Browser.class);
  private final WebDriver driver = mock(WebDriver.class);

  private SimpleMeterRegistry meters;
  private SessionRegistry registry;
  private GridPool pool;
  private SessionService sessions;
  private CaptureService captures;

  @BeforeEach
  void setUp() throws Exception {
    MockScreenshots.dispatch(browser);
    when(connector.createBrowser(any(), any())).thenReturn(browser);
    when(connector.createMobileDevice(any(), any())).thenReturn(mock(MobileDevice.class));
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    wire(false, 1800);
  }

  private void wire(boolean browserStack, int absoluteTtlSeconds) {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(300, absoluteTtlSeconds, 5, 500),
            new EngineProperties.SeleniumProps("http://s:4444/wd/hub", 1000, 1000),
            new EngineProperties.AppiumProps("http://a:4723/wd/hub", 1000, 1000),
            new EngineProperties.BrowserStackProps(
                browserStack,
                "https://hub.browserstack.com/wd/hub",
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
    meters = new SimpleMeterRegistry();
    registry = TestSessions.registry(props);
    pool = new GridPool(props, 2, meters);
    var drivers = new GridConnectorDriverFactory(connector, props, pool);
    var executor =
        new SessionExecutor(store, registry, new SessionLocks(props, store), new SeleniumGuard());
    sessions =
        new SessionService(
            new SessionLauncher(
                new SessionLifecycle(store, registry, TestSessions.noEvents()),
                registry,
                drivers,
                pool,
                props),
            new SessionLifecycle(store, registry, TestSessions.noEvents()),
            store,
            executor,
            tracker);
    DnsResolver publicHost = host -> new InetAddress[] {InetAddress.getByName("8.8.8.8")};
    captures =
        new CaptureService(
            new SessionLauncher(
                new SessionLifecycle(store, registry, TestSessions.noEvents()),
                registry,
                drivers,
                pool,
                props),
            new SessionLifecycle(store, registry, TestSessions.noEvents()),
            store,
            new CaptureScreenshotCache(props, 1 << 20, new SimpleMeterRegistry()),
            new NavigationPolicy(new UrlSafetyValidator(props, meters, publicHost)),
            new ScreenshotRenderer(meters),
            executor,
            tracker);
  }

  private UUID open(BrowserType type, Integer idleTtlSeconds) {
    return sessions.create(new CreateSessionRequest(type, idleTtlSeconds), ALICE).sessionId();
  }

  private void capture(BrowserType type) {
    captures.capture(
        new CaptureRequest("https://example.com", type, null, null, null, null), ALICE);
  }

  private double leases() {
    return meters.get("bs_grid_leases_in_use").gauges().stream().mapToDouble(Gauge::value).sum();
  }

  private void assertAllFree() {
    assertThat(leases()).isZero();
    assertThat(registry.size()).isZero();
    assertThat(registry.availablePermits()).isEqualTo(5);
  }

  private void reap() throws InterruptedException {
    Thread.sleep(10);
    new SessionReaper(
            new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
            store,
            registry,
            meters,
            mock(io.browserservice.api.session.ProxySessionCloser.class))
        .reap();
  }

  @Test
  void clientCloseReleasesTheLease() {
    UUID id = open(BrowserType.CHROME, null);
    assertThat(leases()).isEqualTo(1);

    sessions.close(id, ALICE);

    assertAllFree();
  }

  // A second release would free the slot that the other session still holds.
  @Test
  void endingSessionTwiceFreesOnlyItsOwnLease() throws InterruptedException {
    UUID id = open(BrowserType.CHROME, 0);
    open(BrowserType.CHROME, null);

    sessions.close(id, ALICE);
    assertThatThrownBy(() -> sessions.close(id, ALICE))
        .isInstanceOf(SessionNotFoundException.class);
    assertThat(registry.remove(id)).isFalse();
    reap();

    assertThat(leases()).isEqualTo(1);
  }

  @Test
  void idleExpiryReleasesTheLease() throws InterruptedException {
    open(BrowserType.CHROME, 0);

    reap();

    assertAllFree();
  }

  @Test
  void absoluteExpiryReleasesTheLease() throws InterruptedException {
    wire(false, 0);
    open(BrowserType.FIREFOX, null);

    reap();

    assertAllFree();
  }

  @Test
  void closingCrashedBrowserReleasesTheLease() {
    doThrow(new WebDriverException("browser is gone")).when(browser).close();
    UUID id = open(BrowserType.CHROME, null);

    sessions.close(id, ALICE);

    assertAllFree();
  }

  @Test
  void errorWhileClosingStillReleasesTheLease() {
    doThrow(new AssertionError("quit blew up")).when(browser).close();
    UUID id = open(BrowserType.CHROME, null);

    assertThatThrownBy(() -> sessions.close(id, ALICE)).isInstanceOf(AssertionError.class);

    assertThat(leases()).isZero();
  }

  @Test
  void failedBrowserCreateReleasesTheLease() throws MalformedURLException {
    when(connector.createBrowser(any(), any())).thenThrow(new WebDriverException("no browser"));

    assertThatThrownBy(() -> open(BrowserType.CHROME, null))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertAllFree();

    assertThatThrownBy(() -> capture(BrowserType.CHROME))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertAllFree();
  }

  @ParameterizedTest
  @ValueSource(classes = {IllegalStateException.class, AssertionError.class})
  void failureAfterTheBrowserOpenedReleasesTheLease(Class<? extends Throwable> failure) {
    doThrow(mock(failure)).when(tracker).recordCreate(any());

    assertThatThrownBy(() -> open(BrowserType.CHROME, null)).isInstanceOf(failure);

    assertAllFree();
  }

  @Test
  void captureCompletionReleasesTheLease() {
    capture(BrowserType.CHROME);

    assertAllFree();
  }

  @Test
  void failedCaptureReleasesTheLease() {
    doThrow(new WebDriverException("tab crashed")).when(browser).navigateTo(any());

    assertThatThrownBy(() -> capture(BrowserType.CHROME)).isInstanceOf(RuntimeException.class);

    assertAllFree();
  }

  @Test
  void fullPoolIsGridExhaustedAndKeepsNoSessionPermit() {
    final UUID first = open(BrowserType.CHROME, null);
    final UUID second = open(BrowserType.CHROME, null);

    assertThatThrownBy(() -> open(BrowserType.CHROME, null))
        .isInstanceOf(GridExhaustedException.class);
    assertThatThrownBy(() -> capture(BrowserType.CHROME))
        .isInstanceOf(GridExhaustedException.class);

    assertThat(registry.availablePermits()).isEqualTo(3);
    sessions.close(first, ALICE);
    sessions.close(second, ALICE);
    assertAllFree();
  }

  @ParameterizedTest
  @EnumSource(
      value = BrowserType.class,
      names = {"ANDROID", "IOS"})
  void mobileSessionsAndCapturesTakeNoLease(BrowserType type) throws Exception {
    MobileDevice device = mock(MobileDevice.class);
    MockScreenshots.dispatch(device);
    MockScreenshots.dispatch(device);
    when(device.getDriver()).thenReturn(driver);
    when(device.getViewportScreenshot()).thenReturn(TestPng.of(1, 1));
    when(connector.createMobileDevice(any(), any())).thenReturn(device);
    pool.acquire();
    pool.acquire();

    // A full Selenium pool does not stand in their way.
    UUID id = open(type, null);
    capture(type);
    sessions.close(id, ALICE);

    assertThat(leases()).isEqualTo(2);
  }

  @Test
  void browserStackSessionsAndCapturesTakeNoLease() {
    wire(true, 1800);

    UUID id = open(BrowserType.CHROME, null);
    assertThat(leases()).isZero();
    capture(BrowserType.CHROME);
    sessions.close(id, ALICE);

    assertAllFree();
  }

  @Test
  void rejectedCaptureUrlNeverOpensBrowser() {
    assertThatThrownBy(
            () ->
                captures.capture(
                    new CaptureRequest(
                        "file:///etc/passwd", BrowserType.CHROME, null, null, null, null),
                    ALICE))
        .isInstanceOf(RuntimeException.class);

    verifyNoInteractions(connector);
    assertAllFree();
  }
}
