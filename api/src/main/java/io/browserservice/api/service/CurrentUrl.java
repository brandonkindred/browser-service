package io.browserservice.api.service;

import org.openqa.selenium.WebDriver;

/** Reads a driver's current URL where a failure to do so must not fail the request. */
final class CurrentUrl {

  private CurrentUrl() {}

  /** The current URL, or null if the driver cannot give it. */
  // Any failure of the driver means that there is no URL to report.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  static String orNull(WebDriver driver) {
    try {
      return driver.getCurrentUrl();
    } catch (Exception e) {
      return null;
    }
  }
}
