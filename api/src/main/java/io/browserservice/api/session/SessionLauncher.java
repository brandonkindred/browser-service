package io.browserservice.api.session;

import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.config.EngineProperties;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Opens every session: takes the permit and the grid slot, has the browser started, records the
 * session and registers it. If a step fails, whatever the earlier ones took is given back once.
 * Ending an opened session is not its job.
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "Holds injected collaborators, which are shared on purpose")
@Singleton
public class SessionLauncher {

  private final SessionLifecycle lifecycle;
  private final SessionRegistry registry;
  private final DriverFactory drivers;
  private final GridPool pool;
  private final Duration defaultIdleTtl;
  private final Duration absoluteTtl;

  /** Takes the time limits of a session from configuration. */
  public SessionLauncher(
      SessionLifecycle lifecycle,
      SessionRegistry registry,
      DriverFactory drivers,
      GridPool pool,
      EngineProperties props) {
    this.lifecycle = lifecycle;
    this.registry = registry;
    this.drivers = drivers;
    this.pool = pool;
    this.defaultIdleTtl = Duration.ofSeconds(props.session().idleTtlSeconds());
    this.absoluteTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
  }

  /**
   * Opens a {@code /v1} session or capture.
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
        rollBack(handle, () -> registry.releasePermit(type));
      }
    }
  }

  /**
   * Opens a session whose browser the caller starts on a grid replica of this pod.
   *
   * @param start starts the browser on the leased replica. The session it returns owns the lease
   *     and releases it when closed; if it returns none, or throws, the lease is released here.
   * @param beforeOpen runs once the browser is up and before anyone can see the session
   * @return the response that {@code start} returned
   * @throws io.browserservice.api.error.SessionCapExceededException if no permit is free
   * @throws io.browserservice.api.error.GridExhaustedException if every Selenium replica is full
   */
  public <S extends ManagedSession, R> R launchOnGrid(
      Function<GridPool.Lease, Started<S, R>> start, Consumer<? super S> beforeOpen) {
    registry.acquirePermit();
    GridPool.Lease lease = null;
    S session = null;
    boolean launched = false;
    try {
      lease = pool.acquire();
      Started<S, R> started = start.apply(lease);
      session = started.session();
      if (session != null) {
        beforeOpen.accept(session);
        registry.register(session);
        launched = true;
      }
      return started.response();
    } finally {
      if (!launched) {
        GridPool.Lease unused = lease;
        rollBack(
            session,
            () -> {
              if (unused != null) {
                unused.release();
              }
              registry.releasePermit();
            });
      }
    }
  }

  // Undoes a launch. Without a session, release gives back all that was taken.
  private void rollBack(ManagedSession session, Runnable release) {
    if (session == null) {
      release.run();
      return;
    }
    // A registered session is closed, and its permit given back, by the registry.
    if (registry.remove(session.key()) || session.isClosed()) {
      return;
    }
    try {
      session.closeOnce();
    } finally {
      release.run();
    }
  }

  /**
   * What starting a browser on the grid came to.
   *
   * @param session the session to open, or null if the grid started no browser
   * @param response the grid's answer, which goes back to the caller either way
   */
  public record Started<S extends ManagedSession, R>(S session, R response) {}

  /** An opened session and its driver. */
  public record Launched(SessionRecord session, SessionHandle handle) {}
}
