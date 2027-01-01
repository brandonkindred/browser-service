package io.browserservice.api.session;

import com.looksee.browser.enums.BrowserType;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * The metadata of a {@code /v1} session: plain data that can be stored anywhere, through {@link
 * SessionStore}. The driver, lock and element handles, which exist only on the pod that owns the
 * session, are in {@link DriverBinding}.
 *
 * <p>Immutable, so a reference to one is a consistent snapshot that any thread can read. A session
 * is open for as long as the store has its record.
 *
 * @param auditUrl last URL requested through navigate, for the audit trail; may be null, and may
 *     carry credentials, so {@link #toString()} leaves it out
 */
public record SessionRecord(
    UUID id,
    CallerId owner,
    BrowserType browserType,
    boolean mobile,
    Instant createdAt,
    Instant lastUsedAt,
    Duration idleTtl,
    Duration absoluteTtl,
    String auditUrl)
    implements Serializable {

  /** Rejects a record without an identity, an owner or timestamps. */
  public SessionRecord {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(owner, "owner");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(lastUsedAt, "lastUsedAt");
  }

  /** The record of a session opened now, under a new id. */
  public static SessionRecord open(
      CallerId owner, BrowserType browserType, Duration idleTtl, Duration absoluteTtl) {
    Instant now = Instant.now();
    return new SessionRecord(
        UUID.randomUUID(),
        owner,
        browserType,
        browserType.isMobile(),
        now,
        now,
        idleTtl,
        absoluteTtl,
        null);
  }

  /** The earlier of the idle and absolute deadlines. */
  public Instant expiresAt() {
    Instant idleExpiry = lastUsedAt.plus(idleTtl);
    Instant absoluteExpiry = createdAt.plus(absoluteTtl);
    return idleExpiry.isBefore(absoluteExpiry) ? idleExpiry : absoluteExpiry;
  }

  /** Whether either deadline has passed at {@code now}. */
  public boolean isExpired(Instant now) {
    return now.isAfter(createdAt.plus(absoluteTtl)) || now.isAfter(lastUsedAt.plus(idleTtl));
  }

  /**
   * Reports which deadline is responsible for this session's expiry at {@code now}. Mirrors what
   * the reaper records in logs and metrics. If both deadlines have passed, the chronologically
   * earlier one wins; if neither has passed, the soonest-to-trip one is returned so callers can
   * still reason about the next reap.
   */
  public ExpiryReason expiryReason(Instant now) {
    Instant idleDeadline = lastUsedAt.plus(idleTtl);
    Instant absoluteDeadline = createdAt.plus(absoluteTtl);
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

  /**
   * As {@link #expiryReason(Instant)}, but a session with a running command is not idle, so only
   * the absolute limit can have ended it.
   */
  public ExpiryReason expiryReason(Instant now, boolean commandRunning) {
    return commandRunning ? ExpiryReason.ABSOLUTE : expiryReason(now);
  }

  /** A copy last used at {@code when}. */
  SessionRecord withLastUsedAt(Instant when) {
    return new SessionRecord(
        id, owner, browserType, mobile, createdAt, when, idleTtl, absoluteTtl, auditUrl);
  }

  /** A copy that remembers {@code url}. */
  SessionRecord withAuditUrl(String url) {
    return new SessionRecord(
        id, owner, browserType, mobile, createdAt, lastUsedAt, idleTtl, absoluteTtl, url);
  }

  @Override
  public String toString() {
    return "SessionRecord[id="
        + id
        + ", owner="
        + owner.value()
        + ", browserType="
        + browserType
        + ", createdAt="
        + createdAt
        + ", lastUsedAt="
        + lastUsedAt
        + "]";
  }

  /** Which deadline ended a session. */
  public enum ExpiryReason {
    IDLE,
    ABSOLUTE;

    /** The lower-case name used in logs and metric tags. */
    public String wireValue() {
      return name().toLowerCase(Locale.ROOT);
    }
  }
}
