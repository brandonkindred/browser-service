package io.browserservice.api.session;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.audit.AuditedSessions;
import io.browserservice.api.context.CallContext;
import jakarta.inject.Singleton;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.MDC;

/**
 * Starts and ends sessions. For {@code /v1} it keeps the {@link SessionStore} and this pod's {@link
 * SessionRegistry} in step. The store decides who closed a session; the driver is closed after,
 * with no lock held on the store. The browser of a {@code /wd/hub} session is on the grid, so the
 * proxy deletes it and publishes its end; only the record is kept here.
 *
 * <p>Every end is published once, as a {@link SessionEnded}, after the browser has been quit. Where
 * closes of one session overlap, the caller that took the record need not be the one quitting the
 * browser, so the event is published by whichever of them finishes last.
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "Holds injected collaborators, which are shared on purpose")
@Singleton
public class SessionLifecycle {

  private final SessionStore store;
  private final SessionRegistry registry;
  private final SessionEvents events;

  // The closes under way for each session.
  private final ConcurrentMap<UUID, Ending> ending = new ConcurrentHashMap<>();

  /** Creates the lifecycle over this pod's store and registry. */
  public SessionLifecycle(SessionStore store, SessionRegistry registry, SessionEvents events) {
    this.store = store;
    this.registry = registry;
    this.events = events;
  }

  /**
   * Opens a session, for which the caller has acquired a permit. The record goes in first, so a
   * registered driver without a record always means a closed session.
   */
  @AuditedSessions
  public void open(SessionRecord session, SessionHandle handle) {
    store.insert(session);
    registry.register(handle);
  }

  /** Stores the record of a {@code /wd/hub} session, before anyone can see the session. */
  public void openOnGrid(SessionRecord session) {
    store.insert(session);
  }

  /** Moves the idle clock of a {@code /wd/hub} session forward to {@code at}. */
  public void touchOnGrid(UUID id, Instant at) {
    store.touch(id, at);
  }

  /** Remembers the last URL a {@code /wd/hub} session was sent to, for the audit trail. */
  public void setGridAuditUrl(UUID id, String url) {
    store.setAuditUrl(id, url);
  }

  /** The last URL a {@code /wd/hub} session was sent to, if it is open and has one. */
  public Optional<String> gridAuditUrl(UUID id) {
    return store.lookup(id).found().map(SessionRecord::auditUrl);
  }

  /**
   * Removes the record of a {@code /wd/hub} session, once the grid has confirmed that its browser
   * is gone. It is not remembered as expired, which only {@code /v1} answers for.
   *
   * @return the final record, if it was still there
   */
  public Optional<SessionRecord> closeOnGrid(UUID id) {
    return store.close(id);
  }

  /**
   * Closes a session this pod holds, and its driver and permit.
   *
   * @param reason why, for the event
   * @return the final record if this call closed the session
   */
  public Optional<SessionRecord> close(UUID id, SessionEnded.Reason reason) {
    Optional<SessionRecord> closed = Optional.empty();
    begin(id);
    try {
      closed = store.close(id);
      return closed;
    } finally {
      try {
        // Even if the store failed or had lost the record: nothing else will quit the browser.
        registry.remove(id);
      } finally {
        end(id, closed.map(session -> Pending.of(session, reason)).orElse(null));
      }
    }
  }

  /**
   * As {@link #close}, but only if the session is expired at {@code now}.
   *
   * @param commandRunning whether a command was running, so that only the absolute limit applied
   */
  public Optional<SessionRecord> expire(UUID id, Instant now, boolean commandRunning) {
    Optional<SessionRecord> expired = Optional.empty();
    begin(id);
    try {
      expired = store.closeIfExpired(id, now, commandRunning);
      return expired;
    } finally {
      try {
        expired.ifPresent(session -> registry.remove(id));
      } finally {
        end(id, expired.map(session -> expiry(session, commandRunning)).orElse(null));
      }
    }
  }

  /**
   * Quits the browser of a session whose record has gone without it, as a shared store can drop
   * one. Does nothing if the record is there, or if a close is about to quit the browser itself.
   *
   * @return whether this call quit the browser
   */
  public boolean discardOrphan(UUID id) {
    // The lookup goes first: a close that took the record is counted until its browser is gone.
    if (store.lookup(id).found().isPresent() || ending.containsKey(id) || !registry.remove(id)) {
      return false;
    }
    events.publish(
        new SessionEnded(
            SessionKind.V1, id, null, SessionEnded.Reason.ORPHANED, Instant.now(), null));
    return true;
  }

  private static Pending expiry(SessionRecord session, boolean commandRunning) {
    return Pending.of(
        session,
        session.expiryReason(commandRunning) == SessionRecord.ExpiryReason.ABSOLUTE
            ? SessionEnded.Reason.ABSOLUTE
            : SessionEnded.Reason.IDLE);
  }

  private void begin(UUID id) {
    ending.merge(id, new Ending(1, null), (current, one) -> current.joined());
  }

  // taken is what to publish, if this close took the record.
  private void end(UUID id, Pending taken) {
    AtomicReference<Pending> due = new AtomicReference<>();
    ending.computeIfPresent(
        id,
        (key, current) -> {
          Pending pending = taken == null ? current.pending() : taken;
          if (current.closes() > 1) {
            return new Ending(current.closes() - 1, pending);
          }
          due.set(pending);
          return null;
        });
    Pending last = due.get();
    if (last != null) {
      publish(id, last);
    }
  }

  // Listeners see the request that ended the session, even if another thread finishes last.
  private void publish(UUID id, Pending ended) {
    Map<String, String> own = MDC.getCopyOfContextMap();
    restore(ended.context());
    try {
      SessionEnded event =
          new SessionEnded(
              SessionKind.V1,
              id,
              SessionEnded.Details.of(ended.session()),
              ended.reason(),
              Instant.now(),
              null);
      CallContext.runAs(ended.request(), () -> events.publish(event));
    } finally {
      restore(own);
    }
  }

  private static void restore(Map<String, String> context) {
    if (context == null) {
      MDC.clear();
    } else {
      MDC.setContextMap(context);
    }
  }

  private record Ending(int closes, Pending pending) {
    Ending joined() {
      return new Ending(closes + 1, pending);
    }
  }

  private record Pending(
      SessionRecord session,
      SessionEnded.Reason reason,
      Map<String, String> context,
      CallContext request) {
    static Pending of(SessionRecord session, SessionEnded.Reason reason) {
      return new Pending(session, reason, MDC.getCopyOfContextMap(), CallContext.current());
    }
  }
}
