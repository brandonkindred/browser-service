package io.browserservice.api.service;

import com.looksee.browser.enums.AlertChoice;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
import io.browserservice.api.dto.AlertRespondRequest;
import io.browserservice.api.dto.AlertStateResponse;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import java.util.UUID;
import java.util.function.Supplier;
import org.openqa.selenium.Alert;
import org.openqa.selenium.NoSuchSessionException;
import org.openqa.selenium.remote.UnreachableBrowserException;
import org.springframework.stereotype.Service;

@Service
public class AlertService {

  private final SessionService sessionService;
  private final SessionLocks locks;
  private final SeleniumGuard guard;

  public AlertService(SessionService sessionService, SessionLocks locks, SeleniumGuard guard) {
    this.sessionService = sessionService;
    this.locks = locks;
    this.guard = guard;
  }

  public AlertStateResponse getAlert(UUID sessionId, CallerId caller) {
    SessionHandle handle = sessionService.requireOwner(sessionId, caller);
    return guard.execute(() -> locks.doWithLock(handle, h -> readAlert(h, true)));
  }

  /**
   * Reads the current alert state assuming the caller already holds the session lock. Used by the
   * WS {@code AlertWatcher} (under {@code tryDoWithLock}, which must not refresh idle TTL). Unlike
   * {@link #getAlert(UUID, CallerId)} it is unguarded and never propagates driver failures.
   */
  public static AlertStateResponse peekAlert(SessionHandle handle) {
    return readAlert(handle, false);
  }

  /** Not retried: accept / dismiss are not idempotent. */
  @Audited(value = AuditType.DOM_ACTION, action = "alert.respond")
  public void respond(UUID sessionId, CallerId caller, AlertRespondRequest req) {
    SessionHandle handle = sessionService.requireOwner(sessionId, caller);
    guard.execute(
        () -> {
          locks.doWithLockVoid(
              handle,
              h -> {
                Alert alert = nullOnFailure(() -> h.driver().switchTo().alert(), true);
                if (alert == null) {
                  return;
                }
                if (req.input() != null && !req.input().isEmpty()) {
                  // sendKeys fails for non-prompt alerts; ignore and continue
                  nullOnFailure(
                      () -> {
                        alert.sendKeys(req.input());
                        return null;
                      },
                      true);
                }
                if (req.choice() == AlertChoice.ACCEPT) {
                  alert.accept();
                } else {
                  alert.dismiss();
                }
              });
          return null;
        });
  }

  private static AlertStateResponse readAlert(SessionHandle handle, boolean propagateTransport) {
    Alert alert = nullOnFailure(() -> handle.driver().switchTo().alert(), propagateTransport);
    if (alert == null) {
      return new AlertStateResponse(false, null);
    }
    return new AlertStateResponse(true, nullOnFailure(alert::getText, propagateTransport));
  }

  /**
   * Returns {@code null} if {@code call} throws, which covers "no alert present". With {@code
   * propagateTransport}, transport failures are rethrown so {@link SeleniumGuard}'s circuit breaker
   * sees them.
   */
  private static <T> T nullOnFailure(Supplier<T> call, boolean propagateTransport) {
    try {
      return call.get();
    } catch (UnreachableBrowserException | NoSuchSessionException e) {
      if (propagateTransport) {
        throw e;
      }
      return null;
    } catch (Exception e) {
      return null;
    }
  }
}
