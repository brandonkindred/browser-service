package io.browserservice.api.webdriver;

import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import java.time.Instant;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Tracks a WebDriver session created through the proxy endpoint. Maps the grid's WebDriver session
 * ID to the caller who owns it, with a last-used timestamp for idle-based reaping.
 */
public final class WebDriverSession {

  private final String wdSessionId;
  private final CallerId sessionOwner;
  private final String pinnedGridUrl;
  private final GridPool.Lease replicaLease;
  private final Instant created;
  private volatile Instant lastUsed;
  private volatile String lastUrl;
  private final Lock commandOrder = new ReentrantLock();

  /** Creates a new tracked session with timestamps set to now. */
  public WebDriverSession(
      String wdSessionId, CallerId sessionOwner, String gridUrl, GridPool.Lease lease) {
    this.wdSessionId = wdSessionId;
    this.sessionOwner = sessionOwner;
    this.pinnedGridUrl = gridUrl;
    this.replicaLease = lease;
    this.created = Instant.now();
    this.lastUsed = this.created;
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
