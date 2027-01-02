package io.browserservice.api.service;

import com.looksee.browser.DriverOps;
import com.looksee.browser.TouchDriver;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.error.ApiException;
import io.browserservice.api.error.DesktopSessionRequiredException;
import io.browserservice.api.error.MobileSessionRequiredException;
import io.browserservice.api.error.SessionExpiredException;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.SessionHeldElsewhereException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GoneSessions;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionKind;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionLookup;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The one place that defines how a command runs against an existing session: owner check, check of
 * what the driver supports, session lock, circuit breaker, bulkhead, then the work.
 *
 * <p>The lock is taken before the breaker and bulkhead on purpose. A command queued behind another
 * command on the same session then holds no bulkhead slot, so flooding one session cannot starve
 * the others. The trade-off: such a command waits for the lock before it learns that the breaker is
 * open. See {@code docs/fault-tolerance.md}.
 *
 * <p>Retry and timeout are per-operation policies and stay on the calling service method.
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "Holds injected collaborators, which are shared on purpose")
@ApplicationScoped
public class SessionExecutor {

  /** Which circuit breaker and bulkhead a command runs under. */
  public enum Policy {
    /** Browser, element, alert and describe commands. */
    INTERACTIVE,
    /** Slow full-page captures, which must not take interactive slots. */
    CAPTURE
  }

  /** Work that needs a driver of type {@code D}. */
  @FunctionalInterface
  public interface DriverWork<D extends DriverOps> {
    /** Runs the command on the session's driver. */
    void execute(SessionHandle handle, D driver);
  }

  private final SessionStore store;
  private final SessionRegistry registry;
  private final SessionLocks locks;
  private final SeleniumGuard guard;

  /** Creates the executor over the session store, registry, locks and guard. */
  public SessionExecutor(
      SessionStore store, SessionRegistry registry, SessionLocks locks, SeleniumGuard guard) {
    this.store = store;
    this.registry = registry;
    this.locks = locks;
    this.guard = guard;
  }

  /** Runs {@code work} against the session and returns its result. */
  public <T> T run(
      UUID sessionId, CallerId caller, Policy policy, SessionLocks.SessionWork<T> work) {
    requireOwner(store, sessionId, caller);
    SessionHandle handle = handleOf(sessionId);
    return locks.doWithLock(handle, h -> guarded(policy, () -> work.execute(h)));
  }

  /** {@link #run} for work with no result. */
  public void runVoid(
      UUID sessionId, CallerId caller, Policy policy, SessionLocks.VoidSessionWork work) {
    run(
        sessionId,
        caller,
        policy,
        h -> {
          work.execute(h);
          return null;
        });
  }

  /**
   * {@link #runVoid} for a command that only some drivers support. The session's driver must be a
   * {@code needs}; that is checked after the owner and before the session lock, so the wrong kind
   * of session is reported at once. {@code validate} checks the request, also before the lock.
   */
  public <D extends DriverOps> void runVoid(
      UUID sessionId,
      CallerId caller,
      Policy policy,
      Class<D> needs,
      Runnable validate,
      DriverWork<D> work) {
    requireOwner(store, sessionId, caller);
    SessionHandle handle = handleOf(sessionId);
    DriverOps driver = handle.binding().ops();
    if (!needs.isInstance(driver)) {
      throw needs == TouchDriver.class
          ? new MobileSessionRequiredException()
          : new DesktopSessionRequiredException();
    }
    validate.run();
    locks.doWithLock(
        handle,
        h ->
            guarded(
                policy,
                () -> {
                  work.execute(h, needs.cast(driver));
                  return null;
                }));
  }

  // The session can expire between the owner check and here.
  private SessionHandle handleOf(UUID sessionId) {
    try {
      return registry.get(sessionId);
    } catch (SessionNotFoundException gone) {
      ApiException error = GoneSessions.error(store, sessionId);
      error.addSuppressed(gone);
      throw error;
    }
  }

  /**
   * Looks up the session and verifies that {@code caller} owns it and that this pod holds it, in
   * that order, so another caller learns nothing about where it is.
   */
  static SessionRecord requireOwner(SessionStore store, UUID sessionId, CallerId caller) {
    SessionLookup lookup = store.lookup(sessionId);
    // A /wd/hub session is not one of /v1's, whoever asks.
    if (lookup.found().filter(s -> s.kind() != SessionKind.V1).isPresent()) {
      throw new SessionNotFoundException(sessionId);
    }
    // Anyone else is answered as for an unknown id.
    if (lookup instanceof SessionLookup.Expired expired && expired.owner().equals(caller)) {
      throw new SessionExpiredException(sessionId, expired.reason().wireValue());
    }
    SessionRecord session =
        lookup.found().orElseThrow(() -> new SessionNotFoundException(sessionId));
    if (!session.owner().equals(caller)) {
      throw new SessionForbiddenException(sessionId);
    }
    if (lookup instanceof SessionLookup.HeldElsewhere) {
      throw new SessionHeldElsewhereException(sessionId);
    }
    return session;
  }

  private <T> T guarded(Policy policy, Supplier<T> op) {
    return switch (policy) {
      case INTERACTIVE -> guard.execute(op);
      case CAPTURE -> guard.executeCapture(op);
    };
  }
}
