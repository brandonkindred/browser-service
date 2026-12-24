package io.browserservice.api.service;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.SessionHeldElsewhereException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionLookup;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.UUID;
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
    SessionHandle handle = registry.get(sessionId);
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
   * Looks up the session and verifies that {@code caller} owns it and that this pod holds it, in
   * that order, so another caller learns nothing about where it is.
   */
  static SessionRecord requireOwner(SessionStore store, UUID sessionId, CallerId caller) {
    SessionLookup lookup = store.lookup(sessionId);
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
