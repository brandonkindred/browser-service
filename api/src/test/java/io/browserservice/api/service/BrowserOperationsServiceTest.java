package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.ScreenshotPng;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.DomRemovePreset;
import io.browserservice.api.dto.DomRemoveRequest;
import io.browserservice.api.dto.ExecuteRequest;
import io.browserservice.api.dto.ExecuteResponse;
import io.browserservice.api.dto.MouseMoveMode;
import io.browserservice.api.dto.MouseMoveRequest;
import io.browserservice.api.dto.NavigateRequest;
import io.browserservice.api.dto.NavigateResponse;
import io.browserservice.api.dto.NavigateStatus;
import io.browserservice.api.dto.PageSourceResponse;
import io.browserservice.api.dto.PageStatusResponse;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.dto.ScrollMode;
import io.browserservice.api.dto.ScrollOffset;
import io.browserservice.api.dto.ScrollRequest;
import io.browserservice.api.dto.ViewportStateResponse;
import io.browserservice.api.error.DesktopSessionRequiredException;
import io.browserservice.api.error.ElementHandleNotFoundException;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.testsupport.MockScreenshots;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.awt.image.BufferedImage;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Point;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

class BrowserOperationsServiceTest {

  private final SessionStore store = new InMemorySessionStore();

  private SimpleMeterRegistry meters;

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");

  private SessionRegistry registry;
  private SessionLocks locks;
  private BrowserOperationsService service;
  private UrlSafetyValidator urlValidator;

  @BeforeEach
  void setUp() {
    meters = new SimpleMeterRegistry();
    EngineProperties props = props();
    registry = TestSessions.registry(props);
    locks = new SessionLocks(props, store);
    SessionService sessionService =
        new SessionService(
            new SessionLauncher(
                new SessionLifecycle(store, registry, TestSessions.noEvents()),
                registry,
                org.mockito.Mockito.mock(DriverFactory.class),
                org.mockito.Mockito.mock(GridPool.class),
                props),
            new SessionLifecycle(store, registry, TestSessions.noEvents()),
            store,
            new SessionExecutor(store, registry, locks, new SeleniumGuard()),
            org.mockito.Mockito.mock(BrowserSessionTracker.class));
    urlValidator = permissiveValidator(props);
    service =
        new BrowserOperationsService(
            sessionService,
            new NavigationPolicy(urlValidator),
            new ScreenshotRenderer(meters),
            new SessionExecutor(store, registry, locks, new SeleniumGuard()),
            store);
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
  void navigateDesktopSuccessReturnsLoaded() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    UUID id = register(browser);

    NavigateResponse resp =
        service.navigate(id, ALICE, new NavigateRequest("https://example.com", null));

    assertThat(resp.status()).isEqualTo(NavigateStatus.LOADED);
    assertThat(resp.currentUrl()).isEqualTo("https://example.com");
    verify(browser).navigateTo("https://example.com");
    verify(browser).waitForPageToLoad();
  }

  @Test
  void navigateMobileSuccessReturnsLoaded() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://m.example.com");
    UUID id = registerMobile(device);

    NavigateResponse resp =
        service.navigate(id, ALICE, new NavigateRequest("https://m.example.com", null));
    assertThat(resp.status()).isEqualTo(NavigateStatus.LOADED);
  }

  @Test
  void navigateTimeoutReturnsTimeoutStatus() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    org.mockito.Mockito.doThrow(new TimeoutException("slow")).when(browser).waitForPageToLoad();
    UUID id = register(browser);

    NavigateResponse resp =
        service.navigate(id, ALICE, new NavigateRequest("https://example.com", null));
    assertThat(resp.status()).isEqualTo(NavigateStatus.TIMEOUT);
  }

  @Test
  void navigateToPageThatNeverLoadsWaitsOnce() {
    WebDriver driver =
        mock(WebDriver.class, withSettings().extraInterfaces(JavascriptExecutor.class));
    WebDriver.Options options = mock(WebDriver.Options.class);
    WebDriver.Timeouts timeouts = mock(WebDriver.Timeouts.class);
    when(driver.manage()).thenReturn(options);
    when(options.timeouts()).thenReturn(timeouts);
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    org.mockito.Mockito.doThrow(new TimeoutException("slow"))
        .when(driver)
        .get("https://example.com");
    // The engine reads the viewport size when the session is created.
    when(((JavascriptExecutor) driver)
            .executeScript(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(Object[].class)))
        .thenReturn("100");
    // A real engine session, so that waits are counted across both layers.
    UUID id = register(new Browser(driver, "chrome"));
    org.mockito.Mockito.clearInvocations(driver);

    NavigateResponse resp =
        service.navigate(id, ALICE, new NavigateRequest("https://example.com", null));

    assertThat(resp.status()).isEqualTo(NavigateStatus.TIMEOUT);
    verify(timeouts).pageLoadTimeout(Duration.ofSeconds(30));
    verify(driver).get("https://example.com");
    verify((JavascriptExecutor) driver, never()).executeScript("return document.readyState");
  }

  @Test
  void navigateOtherRuntimeReturnsError() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn(null);
    org.mockito.Mockito.doThrow(new RuntimeException("broken"))
        .when(browser)
        .navigateTo("https://example.com");
    UUID id = register(browser);

    NavigateResponse resp =
        service.navigate(id, ALICE, new NavigateRequest("https://example.com", null));
    assertThat(resp.status()).isEqualTo(NavigateStatus.ERROR);
  }

  @Test
  void navigateRealDriverFailurePropagatesSoBreakerCanSeeIt() {
    // Without re-raising WebDriverException, a dead Selenium replica would still return
    // NavigateStatus.ERROR and the circuit breaker would never see the failure.
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    org.mockito.Mockito.doThrow(new org.openqa.selenium.remote.UnreachableBrowserException("down"))
        .when(browser)
        .navigateTo("https://example.com");
    UUID id = register(browser);

    assertThatThrownBy(
            () -> service.navigate(id, ALICE, new NavigateRequest("https://example.com", null)))
        .isInstanceOf(org.openqa.selenium.remote.UnreachableBrowserException.class);
  }

  @Test
  void getStatusDriverFailurePropagatesSoBreakerCanSeeIt() {
    // Same bug as navigate(): inner try/catch was swallowing WebDriverException, so the
    // @Retry annotation and the shared circuit breaker never saw the failure.
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getSource())
        .thenThrow(new org.openqa.selenium.remote.UnreachableBrowserException("down"));
    UUID id = register(browser);

    assertThatThrownBy(() -> service.getStatus(id, ALICE))
        .isInstanceOf(org.openqa.selenium.remote.UnreachableBrowserException.class);
  }

  @Test
  void navigateRejectedBySsrfGuardSkipsBrowserCall() {
    Browser browser = mock(Browser.class);
    UUID id = register(browser);

    EngineProperties props = props();
    SessionService sessionService =
        new SessionService(
            new SessionLauncher(
                new SessionLifecycle(store, registry, TestSessions.noEvents()),
                registry,
                org.mockito.Mockito.mock(DriverFactory.class),
                org.mockito.Mockito.mock(GridPool.class),
                props),
            new SessionLifecycle(store, registry, TestSessions.noEvents()),
            store,
            new SessionExecutor(store, registry, locks, new SeleniumGuard()),
            org.mockito.Mockito.mock(BrowserSessionTracker.class));
    BrowserOperationsService guarded =
        new BrowserOperationsService(
            sessionService,
            new NavigationPolicy(blockingValidator(props)),
            new ScreenshotRenderer(new SimpleMeterRegistry()),
            new SessionExecutor(store, registry, locks, new SeleniumGuard()),
            store);

    assertThatThrownBy(
            () -> guarded.navigate(id, ALICE, new NavigateRequest("http://internal.example", null)))
        .isInstanceOf(SsrfBlockedException.class);
    org.mockito.Mockito.verifyNoInteractions(browser);
  }

  @Test
  void navigateRejectsWrongOwnerBeforeValidatingUrl() {
    // Authorize first: a bob caller probing alice's session must get session_forbidden,
    // not ssrf_blocked — otherwise the differential response leaks DNS info.
    Browser browser = mock(Browser.class);
    UUID id = register(browser);

    assertThatThrownBy(
            () -> service.navigate(id, BOB, new NavigateRequest("http://internal.example", null)))
        .isInstanceOf(SessionForbiddenException.class);
  }

  @Test
  void getSourceDesktopReturnsHtml() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("u");
    when(browser.getSource()).thenReturn("<html/>");
    UUID id = register(browser);

    PageSourceResponse resp = service.getSource(id, ALICE);
    assertThat(resp.source()).isEqualTo("<html/>");
    assertThat(resp.currentUrl()).isEqualTo("u");
  }

  @Test
  void getSourceMobileReturnsHtml() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("u");
    when(device.getSource()).thenReturn("<html/>");
    UUID id = registerMobile(device);

    PageSourceResponse resp = service.getSource(id, ALICE);
    assertThat(resp.source()).isEqualTo("<html/>");
  }

  @Test
  void getStatusTrueWhen503() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("u");
    when(browser.getSource())
        .thenReturn("<html><title>503 Service Temporarily Unavailable</title></html>");
    UUID id = register(browser);

    PageStatusResponse resp = service.getStatus(id, ALICE);
    assertThat(resp.is503()).isTrue();
  }

  @Test
  void getStatusFalseWhenSourceNot503() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("u");
    when(browser.getSource()).thenReturn("<html><body>ok</body></html>");
    UUID id = register(browser);

    PageStatusResponse resp = service.getStatus(id, ALICE);
    assertThat(resp.is503()).isFalse();
  }

  @Test
  void getStatusFalseWhenSourceUnavailable() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn("u");
    when(browser.getSource()).thenThrow(new RuntimeException("nope"));
    UUID id = register(browser);

    assertThat(service.getStatus(id, ALICE).is503()).isFalse();
  }

  @Test
  void getViewportReturnsSizeAndScroll() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.manage().window().getSize()).thenReturn(new Dimension(800, 600));
    when(browser.getViewportScrollOffset()).thenReturn(new Point(5, 10));
    UUID id = register(browser);

    ViewportStateResponse resp = service.getViewport(id, ALICE);
    assertThat(resp.viewport().width()).isEqualTo(800);
    assertThat(resp.viewport().height()).isEqualTo(600);
    assertThat(resp.scrollOffset().x()).isEqualTo(5);
  }

  @Test
  void scrollToTopInvokesDesktopMethod() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    UUID id = register(browser);

    ScrollOffset offset =
        service.scroll(id, ALICE, new ScrollRequest(ScrollMode.TO_TOP, null, null));
    assertThat(offset.x()).isZero();
    verify(browser).scrollToTopOfPage();
  }

  @Test
  void scrollToBottomDesktopInvokesMethod() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 100));
    UUID id = register(browser);

    service.scroll(id, ALICE, new ScrollRequest(ScrollMode.TO_BOTTOM, null, null));
    verify(browser).scrollToBottomOfPage();
  }

  @Test
  void scrollToElementRequiresHandle() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    assertThatThrownBy(
            () -> service.scroll(id, ALICE, new ScrollRequest(ScrollMode.TO_ELEMENT, null, null)))
        .isInstanceOf(ValidationFailedException.class)
        .hasMessage("element_handle is required for TO_ELEMENT");
  }

  @Test
  void scrollToElementHitsRegistry() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    SessionHandle handle =
        TestSessions.desktop(
            store,
            browser,
            ALICE,
            BrowserType.CHROME,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    WebElement element = mock(WebElement.class);
    String elHandle = handle.binding().elements().put(element);

    service.scroll(handle.id(), ALICE, new ScrollRequest(ScrollMode.TO_ELEMENT, elHandle, null));
    verify(browser).scrollToElement(element);
  }

  @Test
  void scrollToElementMissingHandleThrows() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    assertThatThrownBy(
            () ->
                service.scroll(
                    id, ALICE, new ScrollRequest(ScrollMode.TO_ELEMENT, "el_missing", null)))
        .isInstanceOf(ElementHandleNotFoundException.class);
  }

  @Test
  void scrollToElementCenteredDesktop() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    SessionHandle handle =
        TestSessions.desktop(
            store,
            browser,
            ALICE,
            BrowserType.CHROME,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    WebElement element = mock(WebElement.class);
    String elHandle = handle.binding().elements().put(element);

    service.scroll(
        handle.id(), ALICE, new ScrollRequest(ScrollMode.TO_ELEMENT_CENTERED, elHandle, null));
    verify(browser).scrollToElement(element);
  }

  @Test
  void scrollToElementCenteredOnMobile() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(device.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    SessionHandle handle =
        TestSessions.mobile(
            store,
            device,
            ALICE,
            BrowserType.ANDROID,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    WebElement element = mock(WebElement.class);
    String elHandle = handle.binding().elements().put(element);

    service.scroll(
        handle.id(), ALICE, new ScrollRequest(ScrollMode.TO_ELEMENT_CENTERED, elHandle, null));
    verify(device).scrollToElement(element);
  }

  @Test
  void scrollToElementCenteredRequiresHandle() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    assertThatThrownBy(
            () ->
                service.scroll(
                    id, ALICE, new ScrollRequest(ScrollMode.TO_ELEMENT_CENTERED, "", null)))
        .isInstanceOf(ValidationFailedException.class)
        .hasMessage("element_handle is required for TO_ELEMENT_CENTERED");
  }

  @Test
  void scrollDownPercentRequiresPercent() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    assertThatThrownBy(
            () -> service.scroll(id, ALICE, new ScrollRequest(ScrollMode.DOWN_PERCENT, null, null)))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void scrollDownPercentDesktop() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 100));
    UUID id = register(browser);

    service.scroll(id, ALICE, new ScrollRequest(ScrollMode.DOWN_PERCENT, null, 0.5));
    verify(browser).scrollDownPercent(0.5);
  }

  @Test
  void scrollDownFullDesktop() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 100));
    UUID id = register(browser);

    service.scroll(id, ALICE, new ScrollRequest(ScrollMode.DOWN_FULL, null, null));
    verify(browser).scrollDownFull();
  }

  @Test
  void scrollToTopMobileUsesMobileMethod() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(device.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    SessionHandle handle =
        TestSessions.mobile(
            store,
            device,
            ALICE,
            BrowserType.ANDROID,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);

    service.scroll(handle.id(), ALICE, new ScrollRequest(ScrollMode.TO_TOP, null, null));
    verify(device).scrollToTopOfPage();
  }

  @Test
  void scrollToBottomMobileUsesMobileMethod() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(device.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    SessionHandle handle =
        TestSessions.mobile(
            store,
            device,
            ALICE,
            BrowserType.ANDROID,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);

    service.scroll(handle.id(), ALICE, new ScrollRequest(ScrollMode.TO_BOTTOM, null, null));
    verify(device).scrollToBottomOfPage();
  }

  @Test
  void scrollDownPercentMobile() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(device.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    SessionHandle handle =
        TestSessions.mobile(
            store,
            device,
            ALICE,
            BrowserType.ANDROID,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);

    service.scroll(handle.id(), ALICE, new ScrollRequest(ScrollMode.DOWN_PERCENT, null, 0.25));
    verify(device).scrollDownPercent(0.25);
  }

  @Test
  void scrollDownFullMobile() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    when(device.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    SessionHandle handle =
        TestSessions.mobile(
            store,
            device,
            ALICE,
            BrowserType.ANDROID,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);

    service.scroll(handle.id(), ALICE, new ScrollRequest(ScrollMode.DOWN_FULL, null, null));
    verify(device).scrollDownFull();
  }

  @Test
  void pageScreenshotViewportDesktop() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    ScreenshotPng shot = TestPng.of(4, 2);
    when(browser.getViewportScreenshot()).thenReturn(shot);
    UUID id = register(browser);

    ScreenshotPng result = service.pageScreenshot(id, ALICE, ScreenshotStrategy.VIEWPORT);
    assertThat(result).isEqualTo(shot);
    assertThat(result.width()).isEqualTo(4);
    assertThat(result.height()).isEqualTo(2);
    assertThat(meters.get("screenshot.encode").tag("path", "passthrough").timer().count())
        .isEqualTo(1);
    assertThat(meters.get("screenshot.encode").tag("path", "reencode").timer().count()).isZero();
  }

  @Test
  void pageScreenshotShutterbugDesktop() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
    when(browser.getFullPageScreenshot()).thenReturn(img);
    UUID id = register(browser);

    ScreenshotPng stitched =
        service.pageScreenshot(id, ALICE, ScreenshotStrategy.FULL_PAGE_SHUTTERBUG);
    assertThat(stitched.png()).isNotEmpty();
    assertThat(stitched.width()).isEqualTo(2);
    assertThat(meters.get("screenshot.encode").tag("path", "reencode").timer().count())
        .isEqualTo(1);
  }

  @Test
  void pageScreenshotAshotDesktop() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
    when(browser.getFullPageScreenshotAshot()).thenReturn(img);
    UUID id = register(browser);

    ScreenshotPng stitched = service.pageScreenshot(id, ALICE, ScreenshotStrategy.FULL_PAGE_ASHOT);
    assertThat(stitched.png()).isNotEmpty();
    assertThat(stitched.width()).isEqualTo(2);
    assertThat(meters.get("screenshot.encode").tag("path", "reencode").timer().count())
        .isEqualTo(1);
  }

  @Test
  void pageScreenshotShutterbugPausedDesktop() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
    when(browser.getFullPageScreenshotShutterbug()).thenReturn(img);
    UUID id = register(browser);

    ScreenshotPng stitched =
        service.pageScreenshot(id, ALICE, ScreenshotStrategy.FULL_PAGE_SHUTTERBUG_PAUSED);
    assertThat(stitched.png()).isNotEmpty();
    assertThat(stitched.width()).isEqualTo(2);
    assertThat(meters.get("screenshot.encode").tag("path", "reencode").timer().count())
        .isEqualTo(1);
  }

  @Test
  void pageScreenshotMobileViewport() throws Exception {
    MobileDevice device = mock(MobileDevice.class);
    MockScreenshots.dispatch(device);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    ScreenshotPng shot = TestPng.of(2, 2);
    when(device.getViewportScreenshot()).thenReturn(shot);
    UUID id = registerMobile(device);

    assertThat(service.pageScreenshot(id, ALICE, ScreenshotStrategy.VIEWPORT)).isEqualTo(shot);
  }

  @Test
  void pageScreenshotMobileFullPageUsesViewportPassthrough() throws Exception {
    MobileDevice device = mock(MobileDevice.class);
    MockScreenshots.dispatch(device);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    ScreenshotPng shot = TestPng.of(2, 2);
    when(device.getViewportScreenshot()).thenReturn(shot);
    UUID id = registerMobile(device);

    assertThat(service.pageScreenshot(id, ALICE, ScreenshotStrategy.FULL_PAGE_ASHOT))
        .isEqualTo(shot);
    verify(device).getViewportScreenshot();
  }

  @Test
  void pageScreenshotIoExceptionMapsToUpstream() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(browser.getViewportScreenshot()).thenThrow(new java.io.IOException("disk"));
    UUID id = register(browser);

    assertThatThrownBy(() -> service.pageScreenshot(id, ALICE, ScreenshotStrategy.VIEWPORT))
        .isInstanceOf(io.browserservice.api.error.UpstreamUnavailableException.class);
  }

  @Test
  void removeDomOnMobileThrowsDesktopRequired() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    UUID id = registerMobile(device);

    assertThatThrownBy(
            () -> service.removeDom(id, ALICE, new DomRemoveRequest(DomRemovePreset.GDPR, null)))
        .isInstanceOf(DesktopSessionRequiredException.class);
  }

  @Test
  void removeDomByClassRequiresValue() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    assertThatThrownBy(
            () ->
                service.removeDom(id, ALICE, new DomRemoveRequest(DomRemovePreset.BY_CLASS, null)))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void removeDomPresetsCallEngineMethods() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    service.removeDom(id, ALICE, new DomRemoveRequest(DomRemovePreset.DRIFT_CHAT, null));
    verify(browser).removeDriftChat();

    service.removeDom(id, ALICE, new DomRemoveRequest(DomRemovePreset.GDPR_MODAL, null));
    verify(browser).removeGDPRmodals();

    service.removeDom(id, ALICE, new DomRemoveRequest(DomRemovePreset.GDPR, null));
    verify(browser).removeGDPR();

    service.removeDom(id, ALICE, new DomRemoveRequest(DomRemovePreset.BY_CLASS, "chat-widget"));
    verify(browser).removeElement("chat-widget");
  }

  @Test
  void moveMouseOnMobileThrowsDesktopRequired() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    UUID id = registerMobile(device);

    assertThatThrownBy(
            () ->
                service.moveMouse(
                    id, ALICE, new MouseMoveRequest(MouseMoveMode.OUT_OF_FRAME, null, null)))
        .isInstanceOf(DesktopSessionRequiredException.class);
  }

  @Test
  void moveMouseOutOfFrameCallsBrowser() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    service.moveMouse(id, ALICE, new MouseMoveRequest(MouseMoveMode.OUT_OF_FRAME, null, null));
    verify(browser).moveMouseOutOfFrame();
  }

  @Test
  void moveMouseToNonInteractiveRequiresCoordinates() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    assertThatThrownBy(
            () ->
                service.moveMouse(
                    id, ALICE, new MouseMoveRequest(MouseMoveMode.TO_NON_INTERACTIVE, null, 5)))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void moveMouseToNonInteractivePassesPoint() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    service.moveMouse(id, ALICE, new MouseMoveRequest(MouseMoveMode.TO_NON_INTERACTIVE, 10, 20));
    verify(browser).moveMouseToNonInteractive(new Point(10, 20));
  }

  @Test
  void executeScriptReturnsResult() {
    Browser browser = mock(Browser.class);
    WebDriver driver =
        mock(
            WebDriver.class,
            org.mockito.Mockito.withSettings().extraInterfaces(JavascriptExecutor.class));
    when(browser.getDriver()).thenReturn(driver);
    when(((JavascriptExecutor) driver).executeScript("return 42;")).thenReturn(42L);
    UUID id = register(browser);

    ExecuteResponse resp = service.executeScript(id, ALICE, new ExecuteRequest("return 42;", null));
    assertThat(resp.result()).isEqualTo(42L);
  }

  @Test
  void executeScriptPassesArgs() {
    Browser browser = mock(Browser.class);
    WebDriver driver =
        mock(
            WebDriver.class,
            org.mockito.Mockito.withSettings().extraInterfaces(JavascriptExecutor.class));
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    service.executeScript(id, ALICE, new ExecuteRequest("return arguments[0];", List.of("hello")));
    verify((JavascriptExecutor) driver)
        .executeScript("return arguments[0];", new Object[] {"hello"});
  }

  @Test
  void getSourceWithWrongOwnerThrowsSessionForbidden() {
    Browser browser = mock(Browser.class);
    UUID id = register(browser);
    assertThatThrownBy(() -> service.getSource(id, BOB))
        .isInstanceOf(SessionForbiddenException.class);
  }

  private UUID register(Browser browser) {
    SessionHandle handle =
        TestSessions.desktop(
            store,
            browser,
            ALICE,
            BrowserType.CHROME,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    return handle.id();
  }

  private UUID registerMobile(MobileDevice device) {
    SessionHandle handle =
        TestSessions.mobile(
            store,
            device,
            ALICE,
            BrowserType.ANDROID,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    return handle.id();
  }

  private static EngineProperties props() {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, 10, 5000),
        new EngineProperties.SeleniumProps("", 0, 0),
        new EngineProperties.AppiumProps("", 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
