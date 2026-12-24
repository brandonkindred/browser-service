package io.browserservice.api.service;

import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The one place that defines how a command runs against an existing session: owner check, session
 * lock, circuit breaker, bulkhead, then the work.
 *
 * <p>The lock is taken before the breaker and bulkhead on purpose. A command queued behind another
 * command on the same session then holds no bulkhead slot, so flooding one session cannot starve
 * the others. The trade-off: such a command waits for the lock before it learns that the breaker is
 * open. See {@code docs/fault-tolerance.md}.
 *
 * <p>Retry and timeout are per-operation policies and stay on the calling service method.
 */
@ApplicationScoped
public class SessionExecutor {

  /** Which circuit breaker and bulkhead a command runs under. */
  public enum Policy {
    /** Browser, element, alert and describe commands. */
    INTERACTIVE,
    /** Slow full-page captures, which must not take interactive slots. */
    CAPTURE
  }

  private final Function<UUID, SessionHandle> sessions;
  private final SessionLocks locks;
  private final SeleniumGuard guard;

  /** Creates the executor over the session registry, locks and guard. */
  public SessionExecutor(SessionRegistry registry, SessionLocks locks, SeleniumGuard guard) {
    this.sessions = registry::get;
    this.locks = locks;
    this.guard = guard;
  }

  /** Runs {@code work} against the session and returns its result. */
  public <T> T run(
      UUID sessionId, CallerId caller, Policy policy, SessionLocks.SessionWork<T> work) {
    SessionHandle handle = requireOwner(sessions, sessionId, caller);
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

  /** Looks up the session and verifies that {@code caller} owns it. */
  static SessionHandle requireOwner(
      Function<UUID, SessionHandle> sessions, UUID sessionId, CallerId caller) {
    SessionHandle handle = sessions.apply(sessionId);
    if (!handle.record().owner().equals(caller)) {
      throw new SessionForbiddenException(sessionId);
    }
    return handle;
  }

  private <T> T guarded(Policy policy, Supplier<T> op) {
    return switch (policy) {
      case INTERACTIVE -> guard.execute(op);
      case CAPTURE -> guard.executeCapture(op);
    };
  }
}
