package io.browserservice.api.webdriver;

import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.ManagedSession;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Tracks a WebDriver session created through the proxy endpoint. Maps the grid's WebDriver session
 * ID to the caller who owns it, with a last-used timestamp for idle-based reaping. Closing it gives
 * back its replica lease; it does not delete the browser on the grid.
 */
public final class WebDriverSession implements ManagedSession {

  // Not a UUID, so it cannot take the place of a /v1 session in the registry.
  private static final String KEY_PREFIX = "wd:";

  // Proxy sessions have no absolute limit. Finite, so that deadlines can still be computed.
  private static final Duration NO_ABSOLUTE_LIMIT = Duration.ofDays(365_000);

  private final String wdSessionId;
  private final CallerId sessionOwner;
  private final String pinnedGridUrl;
  private final GridPool.Lease replicaLease;
  private final Duration idleLimit;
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
      Duration idleTtl) {
    this.wdSessionId = wdSessionId;
    this.sessionOwner = sessionOwner;
    this.pinnedGridUrl = gridUrl;
    this.replicaLease = lease;
    this.idleLimit = idleTtl;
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

  @Override
  public Duration idleTtl() {
    return idleLimit;
  }

  @Override
  public Duration absoluteTtl() {
    return NO_ABSOLUTE_LIMIT;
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
  @Override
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
