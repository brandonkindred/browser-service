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
import io.browserservice.api.dto.CreateSessionRequest;
import io.browserservice.api.dto.SessionListResponse;
import io.browserservice.api.dto.SessionResponse;
import io.browserservice.api.dto.SessionStateResponse;
import io.browserservice.api.error.SessionCapExceededException;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.SessionTarget;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.Point;
import org.openqa.selenium.WebDriver;

class SessionServiceTest {

  private final SessionStore store = new InMemorySessionStore();

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");

  private SessionRegistry registry;
  private SessionLocks locks;
  private DriverFactory drivers;
  private BrowserSessionTracker tracker;
  private SeleniumGuard guard;
  private SessionService service;

  @BeforeEach
  void setUp() {
    EngineProperties props = props(2);
    registry = TestSessions.registry(props);
    locks = new SessionLocks(props, store);
    drivers = mock(DriverFactory.class);
    tracker = mock(BrowserSessionTracker.class);
    guard = org.mockito.Mockito.spy(new SeleniumGuard());
    service =
        new SessionService(
            new SessionLauncher(
                new SessionLifecycle(
                    store, registry, TestSessions.bookkeeping(tracker, new SimpleMeterRegistry())),
                registry,
                drivers,
                org.mockito.Mockito.mock(GridPool.class),
                props),
            new SessionLifecycle(
                store, registry, TestSessions.bookkeeping(tracker, new SimpleMeterRegistry())),
            store,
            new SessionExecutor(store, registry, locks, guard),
            tracker);
  }

  @Test
  void createDesktopSessionUsesDesktopFactory() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse response =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);

    assertThat(response.browserType()).isEqualTo(BrowserType.CHROME);
    assertThat(response.sessionId()).isNotNull();
    assertThat(response.ownerId()).isEqualTo("test-tenant:alice");
    assertThat(registry.size()).isEqualTo(1);
  }

  @Test
  void createMobileSessionUsesMobileFactory() {
    MobileDevice device = mockMobileWithDriver();
    when(drivers.create(BrowserType.ANDROID))
        .thenReturn(DriverFactory.StartedDriver.unleased(device));

    SessionResponse response =
        service.create(new CreateSessionRequest(BrowserType.ANDROID, 120), ALICE);

    assertThat(response.browserType()).isEqualTo(BrowserType.ANDROID);
    assertThat(response.sessionId()).isNotNull();
  }

  @Test
  void createRespectsIdleTtlOverride() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    service.create(new CreateSessionRequest(BrowserType.CHROME, 42), ALICE);

    // One session was stored
    assertThat(registry.snapshot())
        .singleElement()
        .extracting(handle -> TestSessions.record(store, handle).idleTtl().toSeconds())
        .isEqualTo(42L);
  }

  @Test
  void createFailureReleasesPermit() {
    when(drivers.create(BrowserType.CHROME)).thenThrow(new UpstreamUnavailableException("nope"));

    assertThatThrownBy(
            () -> service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE))
        .isInstanceOf(UpstreamUnavailableException.class);

    assertThat(registry.availablePermits()).isEqualTo(2);
  }

  @Test
  void trackerFailureClosesBrowserAndReleasesPermit() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));
    org.mockito.Mockito.doThrow(new RuntimeException("db down"))
        .when(tracker)
        .recordCreate(org.mockito.ArgumentMatchers.any(SessionRecord.class));

    assertThatThrownBy(
            () -> service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE))
        .isInstanceOf(RuntimeException.class);

    verify(browser).close();
    assertThat(registry.availablePermits()).isEqualTo(2);
    assertThat(registry.size()).isZero();
  }

  @Test
  void createEnforcesCap() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);

    assertThatThrownBy(
            () -> service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE))
        .isInstanceOf(SessionCapExceededException.class);
  }

  @Test
  void listReturnsAllOpenSessionsForCaller() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    SessionListResponse list = service.list(ALICE);
    assertThat(list.sessions()).hasSize(1);
  }

  @Test
  void listFiltersByCaller() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    service.create(new CreateSessionRequest(BrowserType.CHROME, null), BOB);

    assertThat(service.list(ALICE).sessions())
        .singleElement()
        .extracting(SessionResponse::ownerId)
        .isEqualTo("test-tenant:alice");
    assertThat(service.list(BOB).sessions())
        .singleElement()
        .extracting(SessionResponse::ownerId)
        .isEqualTo("test-tenant:bob");
    assertThat(service.list(CallerId.of("test-tenant", "eve")).sessions()).isEmpty();
  }

  @Test
  void gridSessionsAreNotVisibleToV1() {
    SessionRecord grid =
        SessionRecord.openOnGrid(
            ALICE,
            new SessionTarget.Grid("wd-1", "CHROME"),
            Duration.ofMinutes(5),
            Duration.ofMinutes(30));
    store.insert(grid);

    assertThat(service.list(ALICE).sessions()).isEmpty();
    for (CallerId caller : new CallerId[] {ALICE, BOB}) {
      assertThatThrownBy(() -> service.requireOwner(grid.id(), caller))
          .isInstanceOf(SessionNotFoundException.class);
      assertThatThrownBy(() -> service.describe(grid.id(), caller))
          .isInstanceOf(SessionNotFoundException.class);
      assertThatThrownBy(() -> service.close(grid.id(), caller))
          .isInstanceOf(SessionNotFoundException.class);
    }
    assertThat(store.lookup(grid.id()).found()).contains(grid);
  }

  @Test
  void describeReturnsStateSnapshot() {
    Browser browser = mockBrowserWithDriver();
    when(browser.getViewportScrollOffset()).thenReturn(new Point(10, 20));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    SessionStateResponse state = service.describe(created.sessionId(), ALICE);

    assertThat(state.sessionId()).isEqualTo(created.sessionId());
    assertThat(state.ownerId()).isEqualTo("test-tenant:alice");
    assertThat(state.viewport()).isNotNull();
    assertThat(state.scrollOffset().x()).isEqualTo(10);
    assertThat(state.scrollOffset().y()).isEqualTo(20);
    assertThat(state.lastUsedAt()).isNotNull();
    assertThat(state.idleTtlSeconds()).isPositive();
    assertThat(state.absoluteTtlSeconds()).isPositive();
    assertThat(state.expiresAt())
        .as("expiresAt is min(lastUsedAt + idleTtl, createdAt + absoluteTtl)")
        .isEqualTo(state.lastUsedAt().plusSeconds(state.idleTtlSeconds()));
  }

  @Test
  void describeRunsUnderTheInteractiveGuard() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));
    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);

    service.describe(created.sessionId(), ALICE);

    verify(guard).execute(org.mockito.ArgumentMatchers.any());
  }

  @Test
  void describeUnknownIdThrowsSessionNotFound() {
    assertThatThrownBy(() -> service.describe(UUID.randomUUID(), ALICE))
        .isInstanceOf(SessionNotFoundException.class);
  }

  @Test
  void describeRequiresOwner() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));
    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);

    assertThatThrownBy(() -> service.describe(created.sessionId(), BOB))
        .isInstanceOf(SessionForbiddenException.class);
  }

  @Test
  void describeToleratesDriverFailuresReturningNullableFields() {
    Browser browser = mockBrowserWithDriver();
    when(browser.getDriver().getCurrentUrl()).thenThrow(new RuntimeException("no url"));
    when(browser.getDriver().manage()).thenThrow(new RuntimeException("no manage"));
    when(browser.getViewportScrollOffset()).thenThrow(new RuntimeException("no scroll"));
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    SessionStateResponse state = service.describe(created.sessionId(), ALICE);

    assertThat(state.currentUrl()).isNull();
    assertThat(state.viewport()).isNull();
    assertThat(state.scrollOffset()).isNull();
  }

  @Test
  void closeRemovesSession() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    service.close(created.sessionId(), ALICE);

    verify(browser).close();
    assertThat(registry.size()).isZero();
  }

  @Test
  void closeRequiresOwner() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));
    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);

    assertThatThrownBy(() -> service.close(created.sessionId(), BOB))
        .isInstanceOf(SessionForbiddenException.class);
    assertThat(registry.size()).isEqualTo(1);
  }

  @Test
  void createRecordsSessionInTracker() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);

    org.mockito.ArgumentCaptor<SessionRecord> captor =
        org.mockito.ArgumentCaptor.forClass(SessionRecord.class);
    verify(tracker).recordCreate(captor.capture());
    assertThat(captor.getValue().id()).isEqualTo(created.sessionId());
    assertThat(captor.getValue().owner()).isEqualTo(ALICE);
  }

  @Test
  void closeRecordsClientCloseInTracker() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    service.close(created.sessionId(), ALICE);

    verify(tracker).recordClientClose(created.sessionId());
  }

  @Test
  void closeUnknownIdThrowsSessionNotFound() {
    assertThatThrownBy(() -> service.close(UUID.randomUUID(), ALICE))
        .isInstanceOf(SessionNotFoundException.class);
  }

  @Test
  void requireOwnerHappyPathReturnsRecord() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    SessionRecord session = service.requireOwner(created.sessionId(), ALICE);

    assertThat(session.id()).isEqualTo(created.sessionId());
    assertThat(session.owner()).isEqualTo(ALICE);
  }

  @Test
  void requireOwnerMismatchThrowsSessionForbidden() {
    Browser browser = mockBrowserWithDriver();
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));

    SessionResponse created =
        service.create(new CreateSessionRequest(BrowserType.CHROME, null), ALICE);
    assertThatThrownBy(() -> service.requireOwner(created.sessionId(), BOB))
        .isInstanceOf(SessionForbiddenException.class);
  }

  @Test
  void requireOwnerOnUnknownSessionThrowsSessionNotFound() {
    assertThatThrownBy(() -> service.requireOwner(UUID.randomUUID(), ALICE))
        .isInstanceOf(SessionNotFoundException.class);
  }

  private Browser mockBrowserWithDriver() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.manage().window().getSize()).thenReturn(new Dimension(1024, 768));
    when(driver.getCurrentUrl()).thenReturn("https://example.com");
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    return browser;
  }

  private MobileDevice mockMobileWithDriver() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);
    return device;
  }

  private static EngineProperties props(int max) {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, max, 1000),
        new EngineProperties.SeleniumProps("", 0, 0),
        new EngineProperties.AppiumProps("", 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
