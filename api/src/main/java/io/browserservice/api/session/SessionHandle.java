package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.DriverOps;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A {@code /v1} session: a {@link ManagedSession} bound to a live driver on this pod. */
public final class SessionHandle implements ManagedSession {

  private static final Logger log = LoggerFactory.getLogger(SessionHandle.class);

  private final UUID id;
  private final CallerId owner;
  private final Browser browser; // null iff mobile session
  private final MobileDevice mobileDevice; // null iff desktop session
  private final BrowserType browserType;
  private final Instant createdAt;
  private volatile Instant lastUsedAt;
  private volatile String auditUrl;
  private final Duration idleTtl;
  private final Duration absoluteTtl;
  private final ElementHandleRegistry elements;
  private final Runnable release; // gives back the grid slot, after the browser is quit
  private final ReentrantLock lock;
  private final AtomicBoolean closed;

  private SessionHandle(
      UUID id,
      CallerId owner,
      Browser browser,
      MobileDevice mobileDevice,
      BrowserType type,
      Duration idleTtl,
      Duration absoluteTtl,
      Runnable release) {
    this.id = id;
    this.release = release;
    this.owner = Objects.requireNonNull(owner, "owner");
    this.browser = browser;
    this.mobileDevice = mobileDevice;
    this.browserType = type;
    this.createdAt = Instant.now();
    this.lastUsedAt = this.createdAt;
    this.idleTtl = idleTtl;
    this.absoluteTtl = absoluteTtl;
    this.elements = new ElementHandleRegistry();
    this.lock = new ReentrantLock();
    this.closed = new AtomicBoolean(false);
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
    return new SessionHandle(
        UUID.randomUUID(),
        owner,
        desktop.browser(),
        null,
        type,
        idleTtl,
        absoluteTtl,
        desktop::release);
  }

  public static SessionHandle mobile(
      MobileDevice device,
      CallerId owner,
      BrowserType type,
      Duration idleTtl,
      Duration absoluteTtl) {
    return new SessionHandle(
        UUID.randomUUID(), owner, null, device, type, idleTtl, absoluteTtl, () -> {});
  }

  @Override
  public String auditUrl() {
    return auditUrl;
  }

  public void auditUrl(String url) {
    this.auditUrl = url;
  }

  public UUID id() {
    return id;
  }

  @Override
  public String key() {
    return id.toString();
  }

  @Override
  public CallerId owner() {
    return owner;
  }

  public BrowserType browserType() {
    return browserType;
  }

  @Override
  public Instant createdAt() {
    return createdAt;
  }

  @Override
  public Instant lastUsedAt() {
    return lastUsedAt;
  }

  @Override
  public Duration idleTtl() {
    return idleTtl;
  }

  @Override
  public Duration absoluteTtl() {
    return absoluteTtl;
  }

  public ElementHandleRegistry elements() {
    return elements;
  }

  public ReentrantLock lock() {
    return lock;
  }

  @Override
  public boolean isClosed() {
    return closed.get();
  }

  public boolean isMobile() {
    return mobileDevice != null;
  }

  public Browser asBrowser() {
    if (browser == null) {
      throw new IllegalStateException("session " + id + " is not a desktop session");
    }
    return browser;
  }

  public MobileDevice asMobileDevice() {
    if (mobileDevice == null) {
      throw new IllegalStateException("session " + id + " is not a mobile session");
    }
    return mobileDevice;
  }

  public DriverOps ops() {
    return mobileDevice != null ? mobileDevice : browser;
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
    this.lastUsedAt = Instant.now();
  }

  @Override
  public boolean closeOnce() {
    if (!closed.compareAndSet(false, true)) {
      return false;
    }
    try {
      ops().close();
    } catch (Exception e) {
      log.warn("error while closing session {}: {}", id, e.toString());
    } finally {
      // After the quit, so the replica is not handed out while the browser is still on it.
      release.run();
    }
    elements.clear();
    return true;
  }
}
