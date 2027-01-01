package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.withSettings;

import com.looksee.browser.enums.Action;
import com.looksee.browser.enums.MobileAction;
import com.looksee.browser.utils.HtmlUtils;
import io.appium.java_client.android.AndroidDriver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Interactive;

/** The engine rejects bad input without needing {@code -ea}. */
public class ArgumentChecksTest {

  private static void assertRejects(String argument, Executable call) {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, call);
    assertTrue(e.getMessage().startsWith(argument + " "), e.getMessage());
  }

  private static AbstractWebDriverSession session() {
    return mock(AbstractWebDriverSession.class, CALLS_REAL_METHODS);
  }

  @Test
  public void sessionMethodsRejectNullAndEmpty() {
    assertRejects("url", () -> session().navigateTo(null));
    assertRejects("url", () -> session().navigateTo(""));
    assertRejects("xpath", () -> session().findElement(null));
    assertRejects("xpath", () -> session().findElement(""));
    assertRejects("xpath", () -> session().findWebElementByXpath(""));
    assertRejects("xpath", () -> session().isDisplayed(""));
    assertRejects("element", () -> session().extractAttributes(null));
    assertRejects("element", () -> session().scrollToElement(null));
    assertRejects("className", () -> session().removeElement(""));
  }

  @Test
  public void factoriesAndHelpersRejectNullAndEmpty() {
    assertRejects("driver", () -> new Browser((WebDriver) null, "chrome"));
    assertRejects("driver", () -> new MobileDevice((WebDriver) null, "ios"));
    assertRejects("driver", () -> new ActionFactory(null));
    assertRejects("driver", () -> new MobileActionFactory(null));
    assertRejects("browserType", () -> BrowserFactory.createDriver("", null));
    assertRejects("platformType", () -> MobileFactory.createDriver("", null));
    assertRejects("serverUrl", () -> MobileFactory.createDriver("ios", null));
    assertRejects("source", () -> HtmlUtils.is503Error(null));
  }

  @Test
  public void sendKeysNeedsInput() {
    WebElement element = mock(WebElement.class);
    ActionFactory desktop =
        new ActionFactory(mock(WebDriver.class, withSettings().extraInterfaces(Interactive.class)));
    MobileActionFactory mobile = new MobileActionFactory(mock(AndroidDriver.class));

    for (String input : new String[] {null, ""}) {
      assertThrows(
          MissingInputException.class, () -> desktop.execAction(element, input, Action.SEND_KEYS));
      assertThrows(
          MissingInputException.class,
          () -> mobile.execAction(element, input, MobileAction.SEND_KEYS));
    }
    verifyNoInteractions(element);
  }

  @Test
  public void driversPerformElementAndTouchActions() {
    WebElement element = mock(WebElement.class);
    WebDriver desktopDriver =
        mock(WebDriver.class, withSettings().extraInterfaces(Interactive.class));
    Browser browser = mock(Browser.class, CALLS_REAL_METHODS);
    doReturn(desktopDriver).when(browser).getDriver();
    MobileDevice device = mock(MobileDevice.class, CALLS_REAL_METHODS);
    doReturn(mock(AndroidDriver.class)).when(device).getDriver();

    browser.performAction(element, null, Action.CLICK);
    device.performTouch(element, "hi", MobileAction.SEND_KEYS);

    verify((Interactive) desktopDriver).perform(any());
    verify(element).sendKeys("hi");
  }

  @Test
  public void otherActionsNeedNoInput() {
    WebElement element = mock(WebElement.class);
    ActionFactory desktop =
        new ActionFactory(mock(WebDriver.class, withSettings().extraInterfaces(Interactive.class)));

    assertDoesNotThrow(() -> desktop.execAction(element, null, Action.CLICK));
  }
}
