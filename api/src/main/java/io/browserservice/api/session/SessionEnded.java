package io.browserservice.api.session;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A session has ended and its browser has been quit. Published once for each session, through
 * {@link SessionEvents}.
 *
 * @param kind which surface the session belonged to
 * @param id the id of the session, and of its {@code browser_sessions} row if it has one
 * @param session the final record; null for an orphan, whose record had already gone
 * @param reason why it ended
 * @param endedAt when it ended
 */
public record SessionEnded(
    SessionKind kind, UUID id, SessionRecord session, Reason reason, Instant endedAt) {

  /** Rejects an event that does not say which session ended, why and when. */
  public SessionEnded {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(reason, "reason");
    Objects.requireNonNull(endedAt, "endedAt");
  }

  /** Why a session ended. */
  public enum Reason {
    /** The client asked for it. */
    CLIENT_CLOSED,
    /** It went unused for its idle limit. */
    IDLE,
    /** It reached its absolute limit. */
    ABSOLUTE,
    /** The capture it was opened for is over. */
    CAPTURE_FINISHED,
    /** Its record had gone while its browser was still open. */
    ORPHANED
  }
}
