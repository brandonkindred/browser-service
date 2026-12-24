package io.browserservice.api.session;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.audit.AuditedSessions;
import jakarta.inject.Singleton;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Starts and ends {@code /v1} sessions, keeping the {@link SessionStore} and this pod's {@link
 * SessionRegistry} in step. The store decides who closed a session; the driver is closed after,
 * with no lock held on the store.
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "Holds injected collaborators, which are shared on purpose")
@Singleton
public class SessionLifecycle {

  private final SessionStore store;
  private final SessionRegistry registry;

  /** Creates the lifecycle over this pod's store and registry. */
  public SessionLifecycle(SessionStore store, SessionRegistry registry) {
    this.store = store;
    this.registry = registry;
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
   * @return the final record if this call closed the session
   */
  @AuditedSessions
  public Optional<SessionRecord> close(UUID id) {
    try {
      return store.close(id);
    } finally {
      // Even if the store failed or had lost the record: nothing else will quit the browser.
      registry.remove(id);
    }
  }

  /** As {@link #close}, but only if the session is expired at {@code now}. */
  @AuditedSessions
  public Optional<SessionRecord> expire(UUID id, Instant now) {
    Optional<SessionRecord> expired = store.closeIfExpired(id, now);
    expired.ifPresent(session -> registry.remove(id));
    return expired;
  }
}
