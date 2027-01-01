package com.looksee.browser;

import com.looksee.browser.enums.Action;
import org.openqa.selenium.Point;
import org.openqa.selenium.WebElement;

/** A driver that also supports a mouse, a keyboard and the removal of page overlays. */
public interface DesktopDriver extends DriverOps {

  /** Removes the Drift chat widget from the page. */
  void removeDriftChat();

  /** Removes the GDPR modal from the page. */
  void removeGDPRmodals();

  /** Removes the GDPR element from the page. */
  void removeGDPR();

  /** Removes the first element with the class {@code className}. */
  void removeElement(String className);

  /** Moves the mouse out of the frame to a non-interactive position. */
  void moveMouseOutOfFrame();

  /** Moves the mouse to {@code point}. */
  void moveMouseToNonInteractive(Point point);

  /** Performs a pointer or keyboard action on {@code element}. */
  void performAction(WebElement element, String input, Action action);
}
