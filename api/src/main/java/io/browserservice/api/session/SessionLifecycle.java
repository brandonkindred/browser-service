package io.browserservice.api.session;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.audit.AuditedSessions;
import jakarta.inject.Singleton;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Starts and ends {@code /v1} sessions, keeping the {@link SessionStore} and this pod's {@link
 * SessionRegistry} in step. The store decides who closed a session; the driver is closed after,
 * with no lock held on the store.
 *
 * <p>Every end is published once, as a {@link SessionEnded}, after the browser has been quit.
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "Holds injected collaborators, which are shared on purpose")
@Singleton
public class SessionLifecycle {

  private final SessionStore store;
  private final SessionRegistry registry;
  private final SessionEvents events;

  // How many closes of each session are under way, so that none of them is taken for an orphan.
  private final ConcurrentMap<UUID, Integer> ending = new ConcurrentHashMap<>();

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

  /**
   * Closes a session this pod holds, and its driver and permit.
   *
   * @param reason why, for the event
   * @return the final record if this call closed the session
   */
  @AuditedSessions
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
        end(id);
        closed.ifPresent(session -> publish(session, reason));
      }
    }
  }

  /**
   * As {@link #close}, but only if the session is expired at {@code now}.
   *
   * @param commandRunning whether a command was running, so that only the absolute limit applied
   */
  @AuditedSessions
  public Optional<SessionRecord> expire(UUID id, Instant now, boolean commandRunning) {
    Optional<SessionRecord> expired = Optional.empty();
    begin(id);
    try {
      expired = store.closeIfExpired(id, now);
      return expired;
    } finally {
      try {
        expired.ifPresent(session -> registry.remove(id));
      } finally {
        end(id);
        expired.ifPresent(
            session ->
                publish(
                    session,
                    session.expiryReason(now, commandRunning) == SessionRecord.ExpiryReason.ABSOLUTE
                        ? SessionEnded.Reason.ABSOLUTE
                        : SessionEnded.Reason.IDLE));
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
    if (!(store.lookup(id) instanceof SessionLookup.Missing)
        || ending.containsKey(id)
        || !registry.remove(id)) {
      return false;
    }
    events.publish(
        new SessionEnded(SessionKind.V1, id, null, SessionEnded.Reason.ORPHANED, Instant.now()));
    return true;
  }

  private void publish(SessionRecord session, SessionEnded.Reason reason) {
    events.publish(new SessionEnded(SessionKind.V1, session.id(), session, reason, Instant.now()));
  }

  private void begin(UUID id) {
    ending.merge(id, 1, Integer::sum);
  }

  private void end(UUID id) {
    ending.computeIfPresent(id, (key, count) -> count == 1 ? null : count - 1);
  }
}
