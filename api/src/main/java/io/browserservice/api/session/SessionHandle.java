package io.browserservice.api.session;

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

  /** A session for a started driver, which gives back its grid slot when it closes. */
  public SessionHandle(UUID id, DriverFactory.StartedDriver started) {
    this.sessionId = id;
    this.driverBinding = new DriverBinding(id, started.driver(), started::release);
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
  public boolean isCommandRunning() {
    return driverBinding.isCommandRunning();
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
