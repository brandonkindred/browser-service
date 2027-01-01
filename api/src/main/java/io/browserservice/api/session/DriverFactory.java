package io.browserservice.api.session;

import com.looksee.browser.DriverOps;
import com.looksee.browser.enums.BrowserType;

@FunctionalInterface
public interface DriverFactory {
  /**
   * Starts a desktop browser or a mobile device, whichever {@code type} names. The caller owns the
   * result: after quitting the driver it must call {@link StartedDriver#release()}. A failed create
   * leaves nothing to release.
   *
   * @throws io.browserservice.api.error.GridExhaustedException if every Selenium replica is full
   */
  StartedDriver create(BrowserType type);

  /** A running driver, and the grid slot it occupies, if any. */
  interface StartedDriver {

    /** The driver. */
    DriverOps driver();

    /** Gives back the slot, once the driver has been quit. Safe to call more than once. */
    void release();

    /** A driver whose slot {@code release} gives back. */
    static StartedDriver of(DriverOps driver, Runnable release) {
      return new StartedDriver() {
        @Override
        public DriverOps driver() {
          return driver;
        }

        @Override
        public void release() {
          release.run();
        }
      };
    }

    /**
     * A driver that occupies no slot of the Selenium pool: a mobile device, or a browser on
     * BrowserStack.
     */
    static StartedDriver unleased(DriverOps driver) {
      return of(driver, () -> {});
    }
  }
}
