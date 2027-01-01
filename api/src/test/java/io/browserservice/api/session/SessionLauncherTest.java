package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SessionLauncherTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  private final SessionStore store = new InMemorySessionStore();
  private final SessionRegistry registry = new SessionRegistry(2, 2, false);
  private final DriverFactory drivers = mock(DriverFactory.class);
  private final Browser browser = mock(Browser.class);
  private final AtomicInteger slotReleases = new AtomicInteger();

  private SessionLauncher launcher;

  @BeforeEach
  void setUp() {
    EngineProperties props = mock(EngineProperties.class);
    when(props.session()).thenReturn(new EngineProperties.SessionProps(300, 1800, 2, 500));
    when(drivers.createDesktop(BrowserType.CHROME))
        .thenReturn(DriverFactory.Desktop.of(browser, slotReleases::incrementAndGet));
    launcher =
        new SessionLauncher(
            new SessionLifecycle(store, registry, TestSessions.noEvents()),
            registry,
            drivers,
            org.mockito.Mockito.mock(GridPool.class),
            props);
  }

  @Test
  void opensSessionWithTheConfiguredLimits() {
    SessionLauncher.Launched launched =
        launcher.launch(ALICE, BrowserType.CHROME, null, session -> {});

    assertThat(launched.session().idleTtl()).isEqualTo(Duration.ofSeconds(300));
    assertThat(launched.session().absoluteTtl()).isEqualTo(Duration.ofSeconds(1800));
    assertThat(store.lookup(launched.session().id()).found()).isPresent();
    assertThat(registry.find(launched.session().id())).contains(launched.handle());
    assertThat(registry.availablePermits()).isEqualTo(1);
  }

  @Test
  void errorBeforeOpeningGivesEverythingBackOnce() {
    assertThatThrownBy(
            () ->
                launcher.launch(
                    ALICE,
                    BrowserType.CHROME,
                    null,
                    session -> {
                      throw new AssertionError("boom");
                    }))
        .isInstanceOf(AssertionError.class);

    assertGivenBack();
  }

  // The driver is registered by the time this fails, so the registry must be the one to free it.
  @Test
  void errorAfterRegisteringGivesEverythingBackOnce() {
    SessionLifecycle lifecycle = new SessionLifecycle(store, registry, TestSessions.noEvents());
    SessionLifecycle failing = mock(SessionLifecycle.class);
    org.mockito.Mockito.doAnswer(
            call -> {
              lifecycle.open(call.getArgument(0), call.getArgument(1));
              throw new AssertionError("after open");
            })
        .when(failing)
        .open(any(), any());
    EngineProperties props = mock(EngineProperties.class);
    when(props.session()).thenReturn(new EngineProperties.SessionProps(300, 1800, 2, 500));

    assertThatThrownBy(
            () ->
                new SessionLauncher(
                        failing, registry, drivers, org.mockito.Mockito.mock(GridPool.class), props)
                    .launch(ALICE, BrowserType.CHROME, null, session -> {}))
        .isInstanceOf(AssertionError.class);

    assertGivenBack();
  }

  @Test
  void errorWhileRollingBackStillFreesThePermit() {
    doThrow(new AssertionError("quit blew up")).when(browser).close();

    assertThatThrownBy(
            () ->
                launcher.launch(
                    ALICE,
                    BrowserType.CHROME,
                    null,
                    session -> {
                      throw new IllegalStateException("no database");
                    }))
        .isInstanceOf(AssertionError.class);

    assertGivenBack();
  }

  @Test
  void errorOpeningGridSessionClosesItAndFreesThePermit() {
    EngineProperties props = mock(EngineProperties.class);
    when(props.session()).thenReturn(new EngineProperties.SessionProps(300, 1800, 2, 500));
    when(props.selenium())
        .thenReturn(new EngineProperties.SeleniumProps("http://s:4444/wd/hub", 1000, 1000));
    GridPool pool = new GridPool(props, 1, new SimpleMeterRegistry());
    SessionLauncher grid = TestSessions.gridLauncher(props, registry, pool);
    ManagedSession session = mock(ManagedSession.class);
    when(session.key()).thenReturn("wd:x");
    when(session.closeOnce()).thenReturn(true);

    assertThatThrownBy(
            () ->
                grid.launchOnGrid(
                    lease -> new SessionLauncher.Started<>(session, "started"),
                    started -> {
                      throw new AssertionError("boom");
                    }))
        .isInstanceOf(AssertionError.class);

    verify(session).closeOnce();
    assertThat(registry.availablePermits()).isEqualTo(2);
  }

  private void assertGivenBack() {
    verify(browser).close();
    assertThat(slotReleases).hasValue(1);
    assertThat(registry.availablePermits()).isEqualTo(2);
    assertThat(registry.size()).isZero();
    assertThat(registry.snapshot()).isEmpty();
  }
}
