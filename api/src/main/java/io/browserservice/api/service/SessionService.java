package io.browserservice.api.service;

import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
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
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionRecord;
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

  private final SessionLauncher launcher;
  private final SessionLifecycle lifecycle;
  private final SessionStore store;
  private final SessionExecutor executor;
  private final BrowserSessionTracker tracker;

  public SessionService(
      SessionLauncher launcher,
      SessionLifecycle lifecycle,
      SessionStore store,
      SessionExecutor executor,
      BrowserSessionTracker tracker) {
    this.launcher = launcher;
    this.lifecycle = lifecycle;
    this.store = store;
    this.executor = executor;
    this.tracker = tracker;
  }

  @Audited(value = AuditType.CREATE, action = "session.create", failuresOnly = true)
  public SessionResponse create(CreateSessionRequest req, CallerId caller) {
    Duration idleTtl =
        req.idleTtlSeconds() == null ? null : Duration.ofSeconds(req.idleTtlSeconds());
    SessionRecord session =
        launcher.launch(caller, req.browserType(), idleTtl, tracker::recordCreate).session();
    log.info("created session id={} browserType={}", session.id(), session.browserType());
    return toSummary(session);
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
    if (lifecycle.close(id, SessionEnded.Reason.CLIENT_CLOSED).isPresent()) {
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
