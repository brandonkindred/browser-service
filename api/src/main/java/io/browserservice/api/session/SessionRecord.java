package io.browserservice.api.session;

import com.looksee.browser.enums.BrowserType;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * The metadata of a session: plain data that can be stored anywhere, through {@link SessionStore}.
 * What exists only on the pod that owns the session, such as the driver, is held apart from it.
 *
 * <p>Immutable, so a reference to one is a consistent snapshot that any thread can read. A session
 * is open for as long as the store has its record.
 *
 * @param id the session's id, which is also that of its {@code browser_sessions} row
 * @param target the browser the session drives, which decides its {@link #kind()}
 * @param auditUrl last URL requested through navigate, for the audit trail; may be null, and may
 *     carry credentials, so {@link #toString()} leaves it out
 */
public record SessionRecord(
    UUID id,
    CallerId owner,
    SessionTarget target,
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
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(lastUsedAt, "lastUsedAt");
  }

  /** The record of a {@code /v1} session opened now, under a new id. */
  public static SessionRecord open(
      CallerId owner, BrowserType browserType, Duration idleTtl, Duration absoluteTtl) {
    return openNow(
        UUID.randomUUID(), owner, new SessionTarget.Engine(browserType), idleTtl, absoluteTtl);
  }

  /** The record of a {@code /wd/hub} session opened now. */
  public static SessionRecord openOnGrid(
      CallerId owner, SessionTarget.Grid grid, Duration idleTtl, Duration absoluteTtl) {
    return openNow(gridRowId(grid.sessionId()), owner, grid, idleTtl, absoluteTtl);
  }

  /**
   * The id of a {@code /wd/hub} session. It is derived from the grid's session ID, so that a row
   * can be matched to the audit events.
   */
  public static UUID gridRowId(String gridSessionId) {
    return UUID.nameUUIDFromBytes(gridSessionId.getBytes(StandardCharsets.UTF_8));
  }

  private static SessionRecord openNow(
      UUID id, CallerId owner, SessionTarget target, Duration idleTtl, Duration absoluteTtl) {
    Instant now = Instant.now();
    return new SessionRecord(id, owner, target, now, now, idleTtl, absoluteTtl, null);
  }

  /** What opened the session. A capture counts as {@link SessionKind#V1}. */
  public SessionKind kind() {
    return target instanceof SessionTarget.Grid ? SessionKind.WD_HUB : SessionKind.V1;
  }

  /**
   * The browser of a {@code /v1} session.
   *
   * @throws IllegalStateException for a {@code /wd/hub} session, whose browser the grid names
   */
  public BrowserType browserType() {
    if (target instanceof SessionTarget.Engine engine) {
      return engine.browserType();
    }
    throw new IllegalStateException("a " + kind() + " session has no BrowserType");
  }

  /** Whether the session drives a mobile device that this service started. */
  public boolean mobile() {
    return target instanceof SessionTarget.Engine engine && engine.browserType().isMobile();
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
    return new SessionRecord(id, owner, target, createdAt, when, idleTtl, absoluteTtl, auditUrl);
  }

  /** A copy that remembers {@code url}. */
  SessionRecord withAuditUrl(String url) {
    return new SessionRecord(id, owner, target, createdAt, lastUsedAt, idleTtl, absoluteTtl, url);
  }

  @Override
  public String toString() {
    return "SessionRecord[id="
        + id
        + ", owner="
        + owner.value()
        + ", target="
        + target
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
