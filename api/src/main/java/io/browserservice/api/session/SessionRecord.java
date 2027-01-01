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

  /** When this session expires and why. */
  public SessionDeadlines deadlines() {
    return new SessionDeadlines(createdAt, lastUsedAt, idleTtl, absoluteTtl);
  }

  /** The earlier of the idle and absolute deadlines. */
  public Instant expiresAt() {
    return deadlines().expiresAt();
  }

  /** Whether either deadline has passed at {@code now}. */
  public boolean isExpired(Instant now) {
    return deadlines().isExpired(now);
  }

  /**
   * Which deadline ends this session, as the reaper records in logs and metrics. A session with a
   * running command is not idle, so only the absolute limit can have ended it.
   */
  public ExpiryReason expiryReason(boolean commandRunning) {
    return commandRunning ? ExpiryReason.ABSOLUTE : deadlines().expiryReason();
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
