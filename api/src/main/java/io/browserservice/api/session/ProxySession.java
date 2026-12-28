package io.browserservice.api.session;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** A {@code /wd/hub} session, as much of it as is recorded and counted. */
public interface ProxySession extends ManagedSession {

  /** The id of the session's {@code browser_sessions} row. */
  UUID rowId();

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
