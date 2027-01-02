package io.browserservice.api.webdriver;

import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.ManagedSession;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionTarget;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * What this pod holds for a {@code /wd/hub} session: where its browser is, its slot there and the
 * commands on their way to it. The rest is in its {@link SessionRecord}. Closing it gives back the
 * replica lease; it does not delete the browser on the grid.
 */
public final class WebDriverSession implements ManagedSession {

  private final String wdSessionId;
  private final String pinnedGridUrl;
  private final GridPool.Lease replicaLease;
  private final Lock commandOrder = new ReentrantLock();
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicInteger commands = new AtomicInteger();

  /** Tracks the browser with this grid session ID. */
  public WebDriverSession(String wdSessionId, String gridUrl, GridPool.Lease lease) {
    this.wdSessionId = wdSessionId;
    this.pinnedGridUrl = gridUrl;
    this.replicaLease = lease;
  }

  /** The key the registry files the session with this grid session ID under. */
  static String keyFor(String wdSessionId) {
    return SessionTarget.Grid.keyFor(wdSessionId);
  }

  @Override
  public String key() {
    return keyFor(wdSessionId);
  }

  /** The id of the session's record. */
  public UUID rowId() {
    return rowId(wdSessionId);
  }

  static UUID rowId(String wdSessionId) {
    return SessionRecord.gridRowId(wdSessionId);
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

  /** Returns the grid URL this session is pinned to. */
  public String gridUrl() {
    return pinnedGridUrl;
  }

  /** Returns the session's slot on the replica at {@link #gridUrl()}. */
  GridPool.Lease lease() {
    return replicaLease;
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
}
