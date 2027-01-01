package io.browserservice.api.session;

import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.config.EngineProperties;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * Opens {@code /v1} sessions and captures: takes the permit, starts the browser, stores the record
 * and registers the driver. If a step fails, whatever the earlier ones took is given back once.
 * Ending an opened session is up to {@link SessionLifecycle}.
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "Holds injected collaborators, which are shared on purpose")
@Singleton
public class SessionLauncher {

  private final SessionLifecycle lifecycle;
  private final SessionRegistry registry;
  private final DriverFactory drivers;
  private final Duration defaultIdleTtl;
  private final Duration absoluteTtl;

  /** Takes the time limits of a session from configuration. */
  public SessionLauncher(
      SessionLifecycle lifecycle,
      SessionRegistry registry,
      DriverFactory drivers,
      EngineProperties props) {
    this.lifecycle = lifecycle;
    this.registry = registry;
    this.drivers = drivers;
    this.defaultIdleTtl = Duration.ofSeconds(props.session().idleTtlSeconds());
    this.absoluteTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
  }

  /**
   * Opens a session.
   *
   * @param idleTtl the idle limit, or null for the configured one
   * @param beforeOpen runs once the browser is up and before anyone can see the session; if it
   *     throws, the session is not opened
   * @throws io.browserservice.api.error.SessionCapExceededException if no permit is free
   * @throws io.browserservice.api.error.GridExhaustedException if every Selenium replica is full
   */
  public Launched launch(
      CallerId owner, BrowserType type, Duration idleTtl, Consumer<SessionRecord> beforeOpen) {
    registry.acquirePermit(type);
    SessionHandle handle = null;
    boolean launched = false;
    try {
      Duration idle = idleTtl == null ? defaultIdleTtl : idleTtl;
      // The record is made once the driver is up, so starting it is not counted against it.
      SessionRecord session;
      if (type.isMobile()) {
        MobileDevice device = drivers.createMobile(type);
        session = SessionRecord.open(owner, type, idle, absoluteTtl);
        handle = SessionHandle.mobile(session.id(), device);
      } else {
        DriverFactory.Desktop desktop = drivers.createDesktop(type);
        session = SessionRecord.open(owner, type, idle, absoluteTtl);
        handle = SessionHandle.desktop(session.id(), desktop);
      }
      beforeOpen.accept(session);
      lifecycle.open(session, handle);
      launched = true;
      return new Launched(session, handle);
    } finally {
      // Also on an Error, which would otherwise keep the browser and its replica until restart.
      if (!launched) {
        rollBack(type, handle);
      }
    }
  }

  private void rollBack(BrowserType type, SessionHandle handle) {
    if (handle == null) {
      registry.releasePermit(type);
      return;
    }
    // A registered driver is closed, and its permit given back, by the registry.
    if (registry.remove(handle.id()) || handle.isClosed()) {
      return;
    }
    try {
      handle.closeOnce();
    } finally {
      registry.releasePermit(type);
    }
  }

  /** An opened session and its driver. */
  public record Launched(SessionRecord session, SessionHandle handle) {}
}
