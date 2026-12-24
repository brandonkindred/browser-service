package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.DriverOps;
import com.looksee.browser.MobileDevice;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The part of a {@code /v1} session that exists only on the pod that owns it: the live driver, the
 * session lock and the element handles. The session's metadata is in {@link SessionRecord}.
 */
final class DriverBinding {

  private static final Logger log = LoggerFactory.getLogger(DriverBinding.class);

  private final UUID sessionId;
  private final Browser browser; // null iff mobile session
  private final MobileDevice mobileDevice; // null iff desktop session
  private final Runnable release; // gives back the grid slot, after the browser is quit
  private final ElementHandleRegistry elementRegistry = new ElementHandleRegistry();
  private final ReentrantLock sessionLock = new ReentrantLock();

  DriverBinding(UUID sessionId, Browser browser, MobileDevice mobileDevice, Runnable release) {
    this.sessionId = sessionId;
    this.browser = browser;
    this.mobileDevice = mobileDevice;
    this.release = release;
  }

  ElementHandleRegistry elements() {
    return elementRegistry;
  }

  ReentrantLock lock() {
    return sessionLock;
  }

  Browser asBrowser() {
    if (browser == null) {
      throw new IllegalStateException("session " + sessionId + " is not a desktop session");
    }
    return browser;
  }

  MobileDevice asMobileDevice() {
    if (mobileDevice == null) {
      throw new IllegalStateException("session " + sessionId + " is not a mobile session");
    }
    return mobileDevice;
  }

  DriverOps ops() {
    return mobileDevice != null ? mobileDevice : browser;
  }

  /**
   * Quits the driver, gives back the grid slot and drops the element handles. Must not throw. The
   * caller makes sure that this runs once.
   */
  // A driver that fails to quit must not stop the slot from being given back.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  void close() {
    try {
      ops().close();
    } catch (Exception e) {
      log.warn("error while closing session {}: {}", sessionId, e.toString());
    } finally {
      // After the quit, so the replica is not handed out while the browser is still on it.
      release.run();
    }
    elementRegistry.clear();
  }
}
