package io.browserservice.api.session;

import com.looksee.browser.Browser;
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
    return desktop(id, DriverFactory.Desktop.unleased(browser));
  }

  /** A desktop session that gives back its grid slot when it closes. */
  public static SessionHandle desktop(UUID id, DriverFactory.Desktop desktop) {
    return new SessionHandle(new DriverBinding(id, desktop.browser(), null, desktop::release), id);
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
