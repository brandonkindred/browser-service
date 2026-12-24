package io.browserservice.api.session;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * A session that {@link SessionRegistry} can hold: identity, owner, timestamps, limits and close
 * behaviour. Nothing here needs a live driver, so a session whose browser is driven elsewhere can
 * implement it too.
 *
 * <p>Each session holds one permit of the registry it is registered in, which {@link
 * SessionRegistry#remove(String)} gives back when its {@link #closeOnce()} returns {@code true}.
 */
public interface ManagedSession {

  /** The identifier the registry files this session under, unique across all kinds of session. */
  String key();

  /** The caller the session belongs to. */
  CallerId owner();

  /** When the session was opened. */
  Instant createdAt();

  /** When the session was last used. */
  Instant lastUsedAt();

  /** How long the session may go unused. */
  Duration idleTtl();

  /** How long the session may stay open, however much it is used. */
  Duration absoluteTtl();

  /** Last URL requested through navigate, for the audit trail. May be null. */
  String auditUrl();

  /** Whether the session has been closed. */
  boolean isClosed();

  /**
   * Closes the session and frees what it holds. Returns {@code true} for the one call that closed
   * it, and {@code false} after that. Must not throw.
   */
  boolean closeOnce();

  /** The earlier of the idle and absolute deadlines. */
  default Instant expiresAt() {
    Instant idleExpiry = lastUsedAt().plus(idleTtl());
    Instant absoluteExpiry = createdAt().plus(absoluteTtl());
    return idleExpiry.isBefore(absoluteExpiry) ? idleExpiry : absoluteExpiry;
  }

  /** Whether either deadline has passed at {@code now}. */
  default boolean isExpired(Instant now) {
    return now.isAfter(createdAt().plus(absoluteTtl()))
        || now.isAfter(lastUsedAt().plus(idleTtl()));
  }

  /**
   * Reports which deadline is responsible for this session's expiry at {@code now}. Mirrors what
   * the reaper records in logs and metrics. If both deadlines have passed, the chronologically
   * earlier one wins; if neither has passed, the soonest-to-trip one is returned so callers can
   * still reason about the next reap.
   */
  default ExpiryReason expiryReason(Instant now) {
    Instant idleDeadline = lastUsedAt().plus(idleTtl());
    Instant absoluteDeadline = createdAt().plus(absoluteTtl());
    boolean idleCrossed = !now.isBefore(idleDeadline);
    boolean absoluteCrossed = !now.isBefore(absoluteDeadline);
    if (absoluteCrossed && !idleCrossed) {
      return ExpiryReason.ABSOLUTE;
    }
    if (idleCrossed && !absoluteCrossed) {
      return ExpiryReason.IDLE;
    }
    return absoluteDeadline.isBefore(idleDeadline) ? ExpiryReason.ABSOLUTE : ExpiryReason.IDLE;
  }

  /** Which deadline ended a session. */
  enum ExpiryReason {
    IDLE,
    ABSOLUTE;

    /** The lower-case name used in logs and metric tags. */
    public String wireValue() {
      return name().toLowerCase(Locale.ROOT);
    }
  }
}
