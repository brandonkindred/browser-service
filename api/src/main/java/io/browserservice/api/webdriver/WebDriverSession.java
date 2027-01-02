package io.browserservice.api.webdriver;

import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.ProxySession;
import io.browserservice.api.session.SessionDeadlines;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRecord.ExpiryReason;
import io.browserservice.api.session.SessionTarget;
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
  private final Lock commandOrder = new ReentrantLock();
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicInteger commands = new AtomicInteger();

  private final SessionRecord opened;

  /**
   * Tracks the browser of a {@code /wd/hub} record.
   *
   * @param opened the record of the session as it was opened
   */
  public WebDriverSession(SessionRecord opened, String gridUrl, GridPool.Lease lease) {
    SessionTarget.Grid grid = (SessionTarget.Grid) opened.target();
    this.opened = opened;
    this.wdSessionId = grid.sessionId();
    this.sessionOwner = opened.owner();
    this.pinnedGridUrl = gridUrl;
    this.replicaLease = lease;
    this.browser = grid.browserName();
    this.idleLimit = opened.idleTtl();
    this.absoluteLimit = opened.absoluteTtl();
    this.created = opened.createdAt();
    this.lastUsed = opened.lastUsedAt();
  }

  /** The record to store when the session opens. The store holds the later ones. */
  SessionRecord openingRecord() {
    return opened;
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
    return SessionRecord.gridRowId(wdSessionId);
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

  private SessionDeadlines deadlines() {
    return new SessionDeadlines(created, lastUsed, idleLimit, absoluteLimit);
  }

  /** The earlier of the idle and absolute deadlines. */
  @Override
  public Instant expiresAt() {
    return deadlines().expiresAt();
  }

  @Override
  public boolean isPastAbsoluteLimit(Instant now) {
    return deadlines().isPastAbsoluteLimit(now);
  }

  @Override
  public boolean isExpired(Instant now) {
    return deadlines().isExpired(now);
  }

  @Override
  public ExpiryReason expiryReason() {
    return deadlines().expiryReason();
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

  /** Refreshes the last-used timestamp to now. */
  void touch() {
    this.lastUsed = Instant.now();
  }
}
