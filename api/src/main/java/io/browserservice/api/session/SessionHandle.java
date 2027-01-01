package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.DriverOps;
import com.looksee.browser.MobileDevice;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The entry of a {@code /v1} session in this pod's {@link SessionRegistry}: its id and live driver.
 * Its metadata is in {@link SessionStore}, filed under the same id.
 */
public final class SessionHandle implements ManagedSession {

  private final UUID sessionId;
  private final DriverBinding driverBinding;
  private final AtomicBoolean closed = new AtomicBoolean();

  private SessionHandle(DriverBinding binding, UUID sessionId) {
    this.sessionId = sessionId;
    this.driverBinding = binding;
  }

  public static SessionHandle desktop(UUID id, Browser browser) {
    return of(id, DriverFactory.StartedDriver.unleased(browser));
  }

  /** A session for a started driver, which gives back its grid slot when it closes. */
  public static SessionHandle of(UUID id, DriverFactory.StartedDriver started) {
    DriverOps driver = started.driver();
    Browser browser = driver instanceof Browser desktop ? desktop : null;
    MobileDevice device = browser == null ? (MobileDevice) driver : null;
    return new SessionHandle(new DriverBinding(id, browser, device, started::release), id);
  }

  public static SessionHandle mobile(UUID id, MobileDevice device) {
    return new SessionHandle(new DriverBinding(id, null, device, () -> {}), id);
  }

  /** The live driver, lock and element handles. */
  public DriverBinding binding() {
    return driverBinding;
  }

  public UUID id() {
    return sessionId;
  }

  @Override
  public String key() {
    return sessionId.toString();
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
    driverBinding.close();
    return true;
  }
}
