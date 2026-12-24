package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;

public interface DriverFactory {
  /**
   * Opens a desktop browser. The caller owns the result: after quitting the browser it must call
   * {@link Desktop#release()}. A failed create leaves nothing to release.
   *
   * @throws io.browserservice.api.error.GridExhaustedException if every Selenium replica is full
   */
  Desktop createDesktop(BrowserType type);

  MobileDevice createMobile(BrowserType type);

  /** A desktop browser, and the grid slot it occupies. */
  interface Desktop {

    /** The browser. */
    Browser browser();

    /** Gives back the slot, once the browser has been quit. Safe to call more than once. */
    void release();

    /** A browser whose slot {@code release} gives back. */
    static Desktop of(Browser browser, Runnable release) {
      return new Desktop() {
        @Override
        public Browser browser() {
          return browser;
        }

        @Override
        public void release() {
          release.run();
        }
      };
    }

    /** A browser that occupies no slot of the Selenium pool, such as one on BrowserStack. */
    static Desktop unleased(Browser browser) {
      return of(browser, () -> {});
    }
  }
}
