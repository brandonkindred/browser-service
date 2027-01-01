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
 * @param session what is known of the session; null for an orphan, whose record had already gone
 * @param reason why it ended
 * @param endedAt when it ended
 */
public record SessionEnded(
    SessionKind kind, UUID id, Details session, Reason reason, Instant endedAt) {

  /** Rejects an event that does not say which session ended, why and when. */
  public SessionEnded {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(reason, "reason");
    Objects.requireNonNull(endedAt, "endedAt");
  }

  /**
   * The parts of a session that both surfaces have.
   *
   * @param sessionId the id the client knows it by, which for {@code /wd/hub} is the grid's
   * @param owner the caller who opened it
   * @param browserType the browser it ran
   * @param auditUrl the last URL asked for; may be null, and may carry credentials, so {@link
   *     #toString()} leaves it out
   */
  public record Details(String sessionId, CallerId owner, String browserType, String auditUrl) {

    static Details of(SessionRecord record) {
      return new Details(
          record.id().toString(), record.owner(), record.browserType().name(), record.auditUrl());
    }

    @Override
    public String toString() {
      return "Details[sessionId="
          + sessionId
          + ", owner="
          + owner.value()
          + ", browserType="
          + browserType
          + "]";
    }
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
