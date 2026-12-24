package io.browserservice.api.session;

import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.ManagedSession.ExpiryReason;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The metadata of a {@code /v1} session: plain data that can be stored anywhere. The driver, lock
 * and element handles, which exist only on the pod that owns the session, are in {@link
 * DriverBinding}.
 *
 * <p>Immutable, so a reference to one is a consistent snapshot that any thread can read. A change
 * makes a new record, and {@link SessionHandle} swaps it in atomically.
 *
 * @param auditUrl last URL requested through navigate, for the audit trail; may be null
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
    String auditUrl,
    boolean closed)
    implements Serializable {

  /** Rejects a record without an identity, an owner or timestamps. */
  public SessionRecord {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(owner, "owner");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(lastUsedAt, "lastUsedAt");
  }

  /** The earlier of the idle and absolute deadlines. */
  public Instant expiresAt() {
    return expiresAtFor(createdAt, lastUsedAt, idleTtl, absoluteTtl);
  }

  /** Whether either deadline has passed at {@code now}. */
  public boolean isExpired(Instant now) {
    return isExpiredFor(createdAt, lastUsedAt, idleTtl, absoluteTtl, now);
  }

  /**
   * Reports which deadline is responsible for this session's expiry at {@code now}. Mirrors what
   * the reaper records in logs and metrics. If both deadlines have passed, the chronologically
   * earlier one wins; if neither has passed, the soonest-to-trip one is returned so callers can
   * still reason about the next reap.
   */
  public ExpiryReason expiryReason(Instant now) {
    return expiryReasonFor(createdAt, lastUsedAt, idleTtl, absoluteTtl, now);
  }

  SessionRecord withLastUsedAt(Instant when) {
    return new SessionRecord(
        id, owner, browserType, mobile, createdAt, when, idleTtl, absoluteTtl, auditUrl, closed);
  }

  SessionRecord withAuditUrl(String url) {
    return new SessionRecord(
        id, owner, browserType, mobile, createdAt, lastUsedAt, idleTtl, absoluteTtl, url, closed);
  }

  SessionRecord asClosed() {
    return new SessionRecord(
        id,
        owner,
        browserType,
        mobile,
        createdAt,
        lastUsedAt,
        idleTtl,
        absoluteTtl,
        auditUrl,
        true);
  }

  // The static forms serve ManagedSession implementations that have no record.

  static Instant expiresAtFor(
      Instant createdAt, Instant lastUsedAt, Duration idleTtl, Duration absoluteTtl) {
    Instant idleExpiry = lastUsedAt.plus(idleTtl);
    Instant absoluteExpiry = createdAt.plus(absoluteTtl);
    return idleExpiry.isBefore(absoluteExpiry) ? idleExpiry : absoluteExpiry;
  }

  static boolean isExpiredFor(
      Instant createdAt, Instant lastUsedAt, Duration idleTtl, Duration absoluteTtl, Instant now) {
    return now.isAfter(createdAt.plus(absoluteTtl)) || now.isAfter(lastUsedAt.plus(idleTtl));
  }

  static ExpiryReason expiryReasonFor(
      Instant createdAt, Instant lastUsedAt, Duration idleTtl, Duration absoluteTtl, Instant now) {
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
}
