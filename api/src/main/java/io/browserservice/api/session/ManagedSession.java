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

  /** As {@link SessionRecord#expiresAt()}. */
  default Instant expiresAt() {
    return SessionRecord.expiresAtFor(createdAt(), lastUsedAt(), idleTtl(), absoluteTtl());
  }

  /** As {@link SessionRecord#isExpired(Instant)}. */
  default boolean isExpired(Instant now) {
    return SessionRecord.isExpiredFor(createdAt(), lastUsedAt(), idleTtl(), absoluteTtl(), now);
  }

  /** As {@link SessionRecord#expiryReason(Instant)}. */
  default ExpiryReason expiryReason(Instant now) {
    return SessionRecord.expiryReasonFor(createdAt(), lastUsedAt(), idleTtl(), absoluteTtl(), now);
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
