package io.browserservice.api.session;

import io.browserservice.api.session.SessionRecord.ExpiryReason;
import java.time.Duration;
import java.time.Instant;

/**
 * When a session expires and why. A session has two deadlines: an idle one, measured from when it
 * was last used, and an absolute one, measured from when it was opened.
 *
 * @param createdAt when the session was opened
 * @param lastUsedAt when the session was last used
 * @param idleTtl how long the session may go unused
 * @param absoluteTtl how long the session may live, however busy it is
 */
public record SessionDeadlines(
    Instant createdAt, Instant lastUsedAt, Duration idleTtl, Duration absoluteTtl) {

  /** The earlier of the idle and absolute deadlines. */
  public Instant expiresAt() {
    return expiryReason() == ExpiryReason.ABSOLUTE ? absoluteDeadline() : idleDeadline();
  }

  /** Whether either deadline has passed at {@code now}. */
  public boolean isExpired(Instant now) {
    return now.isAfter(expiresAt());
  }

  /** Whether the absolute deadline has passed at {@code now}. */
  public boolean isPastAbsoluteLimit(Instant now) {
    return now.isAfter(absoluteDeadline());
  }

  /** Which deadline passes first. When both fall together it is the idle one. */
  public ExpiryReason expiryReason() {
    return absoluteDeadline().isBefore(idleDeadline()) ? ExpiryReason.ABSOLUTE : ExpiryReason.IDLE;
  }

  private Instant idleDeadline() {
    return lastUsedAt.plus(idleTtl);
  }

  private Instant absoluteDeadline() {
    return createdAt.plus(absoluteTtl);
  }
}
