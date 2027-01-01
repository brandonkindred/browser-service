package io.browserservice.api.service;

import com.looksee.browser.DriverOps;
import io.browserservice.api.dto.Rect;
import java.util.Map;
import java.util.Optional;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebElement;

/** Finds an element and reads its state, the same way for a session and a capture. */
final class ElementReader {

  private ElementReader() {}

  /** An element and what was read from it. */
  record Reading(
      WebElement element, boolean displayed, Map<String, String> attributes, Rect rect) {}

  /** The element at {@code xpath} and its state, or empty if the page has no such element. */
  static Optional<Reading> read(DriverOps ops, String xpath) {
    WebElement element;
    try {
      element = ops.findElement(xpath);
    } catch (NoSuchElementException e) {
      return Optional.empty();
    }
    return Optional.of(
        new Reading(element, isDisplayed(element), ops.extractAttributes(element), rect(element)));
  }

  // A driver that cannot say counts as not displayed.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private static boolean isDisplayed(WebElement element) {
    try {
      return element.isDisplayed();
    } catch (Exception e) {
      return false;
    }
  }

  // The rect is optional in both responses.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private static Rect rect(WebElement element) {
    try {
      org.openqa.selenium.Rectangle r = element.getRect();
      return new Rect(r.x, r.y, r.width, r.height);
    } catch (Exception e) {
      return null;
    }
  }
}
