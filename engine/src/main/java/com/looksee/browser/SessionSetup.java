package com.looksee.browser;

import com.looksee.browser.utils.Args;
import java.util.function.Supplier;
import org.openqa.selenium.WebDriver;

/** Cleanup for the setup steps that run after a remote session already exists. */
final class SessionSetup {

  private SessionSetup() {
    // Utility class — prevent instantiation
  }

  /**
   * Runs {@code setup} and, if it fails, quits {@code driver} so the remote browser does not stay
   * occupied until the grid times it out.
   *
   * <p>The setup failure is always the one thrown; a failure from {@code quit()} is attached to it
   * as suppressed.
   *
   * @param driver the driver of the session being set up
   * @param setup the remaining setup steps
   * @return the result of {@code setup}
   *     <p>precondition: driver != null precondition: setup != null
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  static <T> T quitOnFailure(WebDriver driver, Supplier<T> setup) {
    Args.notNull(driver, "driver");
    Args.notNull(setup, "setup");

    try {
      return setup.get();
    } catch (Throwable failure) {
      try {
        driver.quit();
      } catch (Throwable quitFailure) {
        failure.addSuppressed(quitFailure);
      }
      throw failure;
    }
  }
}
