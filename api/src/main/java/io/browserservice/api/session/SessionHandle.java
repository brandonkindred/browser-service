package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.DriverOps;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.openqa.selenium.WebDriver;

/** A {@code /v1} session: a {@link ManagedSession} bound to a live driver on this pod. */
public final class SessionHandle implements ManagedSession {

  // Replaced, never mutated. Updates go through the atomic methods, so that concurrent changes to
  // different fields are not lost.
  private final AtomicReference<SessionRecord> current;
  private final DriverBinding binding;

  private SessionHandle(SessionRecord record, DriverBinding binding) {
    this.current = new AtomicReference<>(record);
    this.binding = binding;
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

  /** The session's metadata as it is now. */
  SessionRecord record() {
    return current.get();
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

  public BrowserType browserType() {
    return record().browserType();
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
  public Instant expiresAt() {
    return record().expiresAt();
  }

  @Override
  public boolean isExpired(Instant now) {
    return record().isExpired(now);
  }

  @Override
  public ExpiryReason expiryReason(Instant now) {
    return record().expiryReason(now);
  }

  public ElementHandleRegistry elements() {
    return binding.elements();
  }

  public ReentrantLock lock() {
    return binding.lock();
  }

  @Override
  public boolean isClosed() {
    return record().closed();
  }

  public boolean isMobile() {
    return record().mobile();
  }

  public Browser asBrowser() {
    return binding.asBrowser();
  }

  public MobileDevice asMobileDevice() {
    return binding.asMobileDevice();
  }

  public DriverOps ops() {
    return binding.ops();
  }

  public WebDriver driver() {
    return ops().getDriver();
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
    binding.close();
    return true;
  }
}
