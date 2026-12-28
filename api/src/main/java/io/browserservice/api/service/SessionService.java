package io.browserservice.api.service;

import com.looksee.browser.MobileDevice;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.CreateSessionRequest;
import io.browserservice.api.dto.ScrollOffset;
import io.browserservice.api.dto.SessionListResponse;
import io.browserservice.api.dto.SessionResponse;
import io.browserservice.api.dto.SessionStateResponse;
import io.browserservice.api.dto.Viewport;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.service.SessionExecutor.Policy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverBinding;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.Point;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class SessionService {

  private static final Logger log = LoggerFactory.getLogger(SessionService.class);

  private final SessionLifecycle lifecycle;
  private final SessionStore store;
  private final SessionRegistry registry;
  private final SessionExecutor executor;
  private final DriverFactory drivers;
  private final BrowserSessionTracker tracker;
  private final Duration defaultIdleTtl;
  private final Duration absoluteTtl;

  public SessionService(
      SessionLifecycle lifecycle,
      SessionStore store,
      SessionRegistry registry,
      SessionExecutor executor,
      DriverFactory drivers,
      BrowserSessionTracker tracker,
      EngineProperties props) {
    this.lifecycle = lifecycle;
    this.store = store;
    this.registry = registry;
    this.executor = executor;
    this.drivers = drivers;
    this.tracker = tracker;
    this.defaultIdleTtl = Duration.ofSeconds(props.session().idleTtlSeconds());
    this.absoluteTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
  }

  @Audited(value = AuditType.CREATE, action = "session.create", failuresOnly = true)
  public SessionResponse create(CreateSessionRequest req, CallerId caller) {
    registry.acquirePermit(req.browserType());
    SessionHandle handle = null;
    SessionRecord session = null;
    boolean opened = false;
    boolean created = false;
    try {
      Duration idleTtl =
          req.idleTtlSeconds() == null ? defaultIdleTtl : Duration.ofSeconds(req.idleTtlSeconds());
      // The record is made once the driver is up, so starting it is not counted against it.
      if (req.browserType().isMobile()) {
        MobileDevice device = drivers.createMobile(req.browserType());
        session = SessionRecord.open(caller, req.browserType(), idleTtl, absoluteTtl);
        handle = SessionHandle.mobile(session.id(), device);
      } else {
        DriverFactory.Desktop desktop = drivers.createDesktop(req.browserType());
        session = SessionRecord.open(caller, req.browserType(), idleTtl, absoluteTtl);
        handle = SessionHandle.desktop(session.id(), desktop);
      }
      tracker.recordCreate(session);
      lifecycle.open(session, handle);
      opened = true;
      log.info("created session id={} browserType={}", session.id(), session.browserType());
      SessionResponse response = toSummary(session);
      created = true;
      return response;
    } finally {
      // Also on an Error, which would otherwise keep the browser and its replica until restart.
      if (!created) {
        if (opened) {
          lifecycle.close(session.id());
        } else {
          if (handle != null) {
            handle.closeOnce();
          }
          registry.releasePermit(req.browserType());
        }
      }
    }
  }

  public SessionListResponse list(CallerId caller) {
    List<SessionResponse> items =
        store.listByOwner(caller).stream().map(SessionService::toSummary).toList();
    return new SessionListResponse(items);
  }

  public SessionStateResponse describe(UUID id, CallerId caller) {
    return executor.run(id, caller, Policy.INTERACTIVE, this::toStateLocked);
  }

  @Audited(value = AuditType.CLOSE, action = "session.close", failuresOnly = true)
  public void close(UUID id, CallerId caller) {
    requireOwner(id, caller);
    // Empty if the reaper or another close got there first, and records it.
    if (lifecycle.close(id).isPresent()) {
      tracker.recordClientClose(id);
      log.info("closed session id={}", id);
    }
  }

  /**
   * Looks up the session and verifies the caller owns it. Throws {@link SessionNotFoundException}
   * if there is no such session, {@link io.browserservice.api.error.SessionForbiddenException} if
   * the caller is not the owner and {@link
   * io.browserservice.api.error.SessionHeldElsewhereException} if another pod holds it.
   */
  public SessionRecord requireOwner(UUID id, CallerId caller) {
    return SessionExecutor.requireOwner(store, id, caller);
  }

  private SessionStateResponse toStateLocked(SessionHandle handle) {
    DriverBinding binding = handle.binding();
    WebDriver driver = binding.driver();
    String currentUrl = safeGetCurrentUrl(driver);
    Viewport viewport = safeViewport(driver);
    ScrollOffset scrollOffset = safeScrollOffset(binding);
    SessionRecord session =
        store
            .lookup(handle.id())
            .found()
            .orElseThrow(() -> new SessionNotFoundException(handle.id()));
    return new SessionStateResponse(
        session.id(),
        session.owner().value(),
        session.browserType(),
        session.createdAt(),
        session.lastUsedAt(),
        session.idleTtl().toSeconds(),
        session.absoluteTtl().toSeconds(),
        session.expiresAt(),
        currentUrl,
        viewport,
        scrollOffset);
  }

  private static SessionResponse toSummary(SessionRecord session) {
    return new SessionResponse(
        session.id(),
        session.owner().value(),
        session.browserType(),
        session.createdAt(),
        session.expiresAt());
  }

  private static String safeGetCurrentUrl(WebDriver driver) {
    try {
      return driver.getCurrentUrl();
    } catch (Exception e) {
      return null;
    }
  }

  private static Viewport safeViewport(WebDriver driver) {
    try {
      Dimension size = driver.manage().window().getSize();
      return new Viewport(size.getWidth(), size.getHeight());
    } catch (Exception e) {
      return null;
    }
  }

  private static ScrollOffset safeScrollOffset(DriverBinding binding) {
    try {
      Point p = binding.ops().getViewportScrollOffset();
      return new ScrollOffset(p.getX(), p.getY());
    } catch (Exception e) {
      return null;
    }
  }
}
