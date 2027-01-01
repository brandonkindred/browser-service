package com.looksee.browser;

import com.looksee.browser.enums.MobileAction;
import org.openqa.selenium.WebElement;

/** A driver that also supports touch actions. */
public interface TouchDriver extends DriverOps {

  /** Performs a touch action on {@code element}. */
  void performTouch(WebElement element, String input, MobileAction action);
}
