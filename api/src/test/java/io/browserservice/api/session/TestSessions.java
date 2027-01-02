package io.browserservice.api.session;

import static org.mockito.Mockito.mock;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.persistence.SessionEndedRowListener;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;

/**
 * Builds a session for a test: its record goes into the store, and the returned driver entry is
 * left for the test to register.
 */
public final class TestSessions {

  private TestSessions() {}

  /** A registry whose limits are the configured one, with no pool to hold it to. */
  public static SessionRegistry registry(EngineProperties props) {
    int max = props.session().maxConcurrent();
    return new SessionRegistry(
        max, max, props.browserstack() != null && props.browserstack().inUse());
  }

  /** A lifecycle over its own store, for {@code /wd/hub} sessions. */
  public static SessionLifecycle gridLifecycle(SessionRegistry registry) {
    return new SessionLifecycle(new InMemorySessionStore(), registry, noEvents());
  }

  /** A launcher for {@code /wd/hub} sessions, which take no {@code /v1} driver. */
  public static SessionLauncher gridLauncher(
      EngineProperties props, SessionRegistry registry, GridPool pool) {
    return new SessionLauncher(
        gridLifecycle(registry), registry, mock(DriverFactory.class), pool, props);
  }

  /** Events that nothing listens to. */
  public static SessionEvents noEvents() {
    return new SessionEvents(java.util.List.of());
  }

  /** Events that keep the rows of ended sessions and count the expired ones. */
  public static SessionEvents bookkeeping(BrowserSessionTracker tracker, MeterRegistry meters) {
    return new SessionEvents(
        java.util.List.of(new SessionEndedRowListener(tracker), new ReapedSessionCounter(meters)));
  }

  /** A desktop session for {@code browser}. */
  public static SessionHandle desktop(
      SessionStore store,
      Browser browser,
      CallerId owner,
      BrowserType type,
      Duration idleTtl,
      Duration absoluteTtl) {
    SessionRecord session = SessionRecord.open(owner, type, idleTtl, absoluteTtl);
    store.insert(session);
    return new SessionHandle(session.id(), DriverFactory.StartedDriver.unleased(browser));
  }

  /** A mobile session for {@code device}. */
  public static SessionHandle mobile(
      SessionStore store,
      MobileDevice device,
      CallerId owner,
      BrowserType type,
      Duration idleTtl,
      Duration absoluteTtl) {
    SessionRecord session = SessionRecord.open(owner, type, idleTtl, absoluteTtl);
    store.insert(session);
    return new SessionHandle(session.id(), DriverFactory.StartedDriver.unleased(device));
  }

  /** The record of an open session. */
  public static SessionRecord record(SessionStore store, SessionHandle handle) {
    return store.lookup(handle.id()).found().orElseThrow();
  }
}
