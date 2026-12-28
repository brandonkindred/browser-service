package io.browserservice.api.session;

import io.browserservice.api.session.SessionRecord.ExpiryReason;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** A {@code /wd/hub} session, as much of it as is recorded and counted. */
public interface ProxySession extends ManagedSession {

  /** The id of the session's {@code browser_sessions} row. */
  UUID rowId();

  /** The session ID on the grid. */
  String sessionId();

  /** The caller who owns the session. */
  CallerId owner();

  /** Whether either deadline has passed at {@code now}. */
  boolean isExpired(Instant now);

  /** Whether the absolute deadline has passed at {@code now}. */
  boolean isPastAbsoluteLimit(Instant now);

  /** Which deadline passes first. */
  ExpiryReason expiryReason();

  /** Whether a command, other than a quit, is on its way through the proxy. */
  boolean isCommandRunning();

  /** The browser the grid started. */
  String browserType();

  /** When the session was opened. */
  Instant createdAt();

  /** When a command last reached the session. */
  Instant lastUsedAt();

  /** The earlier of the idle and absolute deadlines. */
  Instant expiresAt();

  /** How long the session may go unused. */
  Duration idleTtl();

  /** How long the session may live. */
  Duration absoluteTtl();
}
