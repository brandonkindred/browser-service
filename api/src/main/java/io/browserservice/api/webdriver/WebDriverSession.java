package io.browserservice.api.webdriver;

import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.ProxySession;
import io.browserservice.api.session.SessionRecord.ExpiryReason;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Tracks a WebDriver session created through the proxy endpoint. Maps the grid's WebDriver session
 * ID to the caller who owns it, with the timestamps that idle and absolute expiry are measured
 * from. Closing it gives back its replica lease; it does not delete the browser on the grid.
 */
public final class WebDriverSession implements ProxySession {

  // Not a UUID, so it cannot take the place of a /v1 session in the registry.
  private static final String KEY_PREFIX = "wd:";

  private final String wdSessionId;
  private final CallerId sessionOwner;
  private final String pinnedGridUrl;
  private final GridPool.Lease replicaLease;
  private final Duration idleLimit;
  private final Duration absoluteLimit;
  private final String browser;
  private final Instant created;
  private volatile Instant lastUsed;
  private volatile String lastUrl;
  private final Lock commandOrder = new ReentrantLock();
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicInteger commands = new AtomicInteger();

  /** Creates a new tracked session with timestamps set to now. */
  public WebDriverSession(
      String wdSessionId,
      CallerId sessionOwner,
      String gridUrl,
      GridPool.Lease lease,
      String browserType,
      Duration idleTtl,
      Duration absoluteTtl) {
    this.wdSessionId = wdSessionId;
    this.sessionOwner = sessionOwner;
    this.pinnedGridUrl = gridUrl;
    this.replicaLease = lease;
    this.browser = browserType;
    this.idleLimit = idleTtl;
    this.absoluteLimit = absoluteTtl;
    this.created = Instant.now();
    this.lastUsed = this.created;
  }

  /** The key the registry files the session with this grid session ID under. */
  static String keyFor(String wdSessionId) {
    return KEY_PREFIX + wdSessionId;
  }

  @Override
  public String key() {
    return keyFor(wdSessionId);
  }

  /** Derived from the grid's session ID, so that a row can be matched to the audit events. */
  @Override
  public UUID rowId() {
    return rowId(wdSessionId);
  }

  static UUID rowId(String wdSessionId) {
    return UUID.nameUUIDFromBytes(wdSessionId.getBytes(StandardCharsets.UTF_8));
  }

  @Override
  public String browserType() {
    return browser;
  }

  @Override
  public String sessionId() {
    return wdSessionId;
  }

  @Override
  public boolean isCommandRunning() {
    return commands.get() > 0;
  }

  void commandStarted() {
    commands.incrementAndGet();
  }

  void commandFinished() {
    commands.decrementAndGet();
  }

  /** Returns the WebDriver session ID on the grid. */
  public String webdriverSessionId() {
    return wdSessionId;
  }

  /** Returns the caller who owns this session. */
  @Override
  public CallerId owner() {
    return sessionOwner;
  }

  /** Returns the grid URL this session is pinned to. */
  public String gridUrl() {
    return pinnedGridUrl;
  }

  /** Returns the session's slot on the replica at {@link #gridUrl()}. */
  GridPool.Lease lease() {
    return replicaLease;
  }

  /** Returns the instant when this session was created. */
  @Override
  public Instant createdAt() {
    return created;
  }

  /** Returns the instant when this session was last used. */
  @Override
  public Instant lastUsedAt() {
    return lastUsed;
  }

  /** Returns how long the session may go unused. */
  @Override
  public Duration idleTtl() {
    return idleLimit;
  }

  /** Returns how long the session may live, however busy it is. */
  @Override
  public Duration absoluteTtl() {
    return absoluteLimit;
  }

  /** The earlier of the idle and absolute deadlines. */
  @Override
  public Instant expiresAt() {
    Instant idleExpiry = lastUsed.plus(idleLimit);
    Instant absoluteExpiry = created.plus(absoluteLimit);
    return idleExpiry.isBefore(absoluteExpiry) ? idleExpiry : absoluteExpiry;
  }

  @Override
  public boolean isPastAbsoluteLimit(Instant now) {
    return now.isAfter(created.plus(absoluteLimit));
  }

  @Override
  public boolean isExpired(Instant now) {
    return now.isAfter(expiresAt());
  }

  // The deadline that passed first, which is the one expiresAt() names.
  @Override
  public ExpiryReason expiryReason() {
    return expiresAt().equals(created.plus(absoluteLimit))
        ? ExpiryReason.ABSOLUTE
        : ExpiryReason.IDLE;
  }

  @Override
  public boolean isClosed() {
    return closed.get();
  }

  @Override
  public boolean closeOnce() {
    if (!closed.compareAndSet(false, true)) {
      return false;
    }
    replicaLease.release();
    return true;
  }

  /** Held around an audited command so the URL it records is the page it ran on. */
  Lock auditLock() {
    return commandOrder;
  }

  /** Last URL navigated to, for the audit trail. */
  public String auditUrl() {
    return lastUrl;
  }

  void auditUrl(String url) {
    this.lastUrl = url;
  }

  /** Refreshes the last-used timestamp to now. */
  void touch() {
    this.lastUsed = Instant.now();
  }
}
