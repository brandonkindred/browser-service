package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** A {@code /v1} session: a {@link ManagedSession} bound to a live driver on this pod. */
public final class SessionHandle implements ManagedSession {

  // Replaced, never mutated. Updates go through the atomic methods, so that concurrent changes to
  // different fields are not lost.
  private final AtomicReference<SessionRecord> current;
  private final DriverBinding driverBinding;

  private SessionHandle(SessionRecord record, DriverBinding binding) {
    this.current = new AtomicReference<>(record);
    this.driverBinding = binding;
  }

  private static SessionHandle open(
      CallerId owner,
      Browser browser,
      MobileDevice mobileDevice,
      BrowserType type,
      Duration idleTtl,
      Duration absoluteTtl,
      Runnable release) {
    UUID id = UUID.randomUUID();
    Instant now = Instant.now();
    return new SessionHandle(
        new SessionRecord(
            id, owner, type, mobileDevice != null, now, now, idleTtl, absoluteTtl, null, false),
        new DriverBinding(id, browser, mobileDevice, release));
  }

  public static SessionHandle desktop(
      Browser browser, CallerId owner, BrowserType type, Duration idleTtl, Duration absoluteTtl) {
    return desktop(DriverFactory.Desktop.unleased(browser), owner, type, idleTtl, absoluteTtl);
  }

  /** A desktop session that gives back its grid slot when it closes. */
  public static SessionHandle desktop(
      DriverFactory.Desktop desktop,
      CallerId owner,
      BrowserType type,
      Duration idleTtl,
      Duration absoluteTtl) {
    return open(owner, desktop.browser(), null, type, idleTtl, absoluteTtl, desktop::release);
  }

  public static SessionHandle mobile(
      MobileDevice device,
      CallerId owner,
      BrowserType type,
      Duration idleTtl,
      Duration absoluteTtl) {
    return open(owner, null, device, type, idleTtl, absoluteTtl, () -> {});
  }

  /**
   * The session's metadata as it is now. The record is a snapshot: it does not follow later
   * changes, so ask again rather than keep one across anything that may change the session.
   */
  public SessionRecord record() {
    return current.get();
  }

  /** The live driver, lock and element handles. */
  public DriverBinding binding() {
    return driverBinding;
  }

  @Override
  public String auditUrl() {
    return record().auditUrl();
  }

  public void auditUrl(String url) {
    current.updateAndGet(r -> r.withAuditUrl(url));
  }

  public UUID id() {
    return record().id();
  }

  @Override
  public String key() {
    return id().toString();
  }

  @Override
  public CallerId owner() {
    return record().owner();
  }

  @Override
  public Instant createdAt() {
    return record().createdAt();
  }

  @Override
  public Instant lastUsedAt() {
    return record().lastUsedAt();
  }

  @Override
  public Duration idleTtl() {
    return record().idleTtl();
  }

  @Override
  public Duration absoluteTtl() {
    return record().absoluteTtl();
  }

  @Override
  public boolean isClosed() {
    return record().closed();
  }

  /**
   * Refreshes the idle clock. Called only by {@link SessionLocks} after a successful lock
   * acquisition. Do not invoke from controllers or read paths — server-driven instrumentation must
   * not extend a session's life.
   */
  void touch() {
    Instant now = Instant.now();
    current.updateAndGet(r -> r.withLastUsedAt(now));
  }

  @Override
  public boolean closeOnce() {
    // Only the call that finds the record still open goes on to close the driver.
    if (current.getAndUpdate(SessionRecord::asClosed).closed()) {
      return false;
    }
    driverBinding.close();
    return true;
  }
}
