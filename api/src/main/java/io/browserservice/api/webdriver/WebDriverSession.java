package io.browserservice.api.webdriver;

import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.ManagedSession;
import io.browserservice.api.session.SessionRecord.ExpiryReason;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Tracks a WebDriver session created through the proxy endpoint. Maps the grid's WebDriver session
 * ID to the caller who owns it, with the timestamps that idle and absolute expiry are measured
 * from. Closing it gives back its replica lease; it does not delete the browser on the grid.
 */
public final class WebDriverSession implements ManagedSession {

  // Not a UUID, so it cannot take the place of a /v1 session in the registry.
  private static final String KEY_PREFIX = "wd:";

  private final String wdSessionId;
  private final CallerId sessionOwner;
  private final String pinnedGridUrl;
  private final GridPool.Lease replicaLease;
  private final Duration idleLimit;
  private final Duration absoluteLimit;
  private final Instant created;
  private volatile Instant lastUsed;
  private volatile String lastUrl;
  private final Lock commandOrder = new ReentrantLock();
  private final AtomicBoolean closed = new AtomicBoolean();

  /** Creates a new tracked session with timestamps set to now. */
  public WebDriverSession(
      String wdSessionId,
      CallerId sessionOwner,
      String gridUrl,
      GridPool.Lease lease,
      Duration idleTtl,
      Duration absoluteTtl) {
    this.wdSessionId = wdSessionId;
    this.sessionOwner = sessionOwner;
    this.pinnedGridUrl = gridUrl;
    this.replicaLease = lease;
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

  /** Returns the WebDriver session ID on the grid. */
  public String webdriverSessionId() {
    return wdSessionId;
  }

  /** Returns the caller who owns this session. */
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
  public Instant createdAt() {
    return created;
  }

  /** Returns the instant when this session was last used. */
  public Instant lastUsedAt() {
    return lastUsed;
  }

  /** Returns how long the session may go unused. */
  public Duration idleTtl() {
    return idleLimit;
  }

  /** Returns how long the session may live, however busy it is. */
  public Duration absoluteTtl() {
    return absoluteLimit;
  }

  /** The earlier of the idle and absolute deadlines. */
  public Instant expiresAt() {
    Instant idleExpiry = lastUsed.plus(idleLimit);
    Instant absoluteExpiry = created.plus(absoluteLimit);
    return idleExpiry.isBefore(absoluteExpiry) ? idleExpiry : absoluteExpiry;
  }

  boolean isPastAbsoluteLimit(Instant now) {
    return now.isAfter(created.plus(absoluteLimit));
  }

  boolean isExpired(Instant now) {
    return now.isAfter(expiresAt());
  }

  // The deadline that passed first, which is the one expiresAt() names.
  ExpiryReason expiryReason() {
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
