package io.browserservice.api.controller;

import static org.hamcrest.Matchers.equalTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.looksee.browser.enums.Action;
import com.looksee.browser.enums.MobileAction;
import io.appium.java_client.PerformsTouchActions;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Interactive;
import org.openqa.selenium.remote.RemoteWebElement;

/** Element find, desktop action and mobile touch endpoints over HTTP. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class ElementsHttpTest extends AbstractHttpTest {

  private static final String FIND = "{\"xpath\":\"//h1\"}";

  private WebElement element() {
    // Appium touch gestures only accept remote elements.
    RemoteWebElement element = mock(RemoteWebElement.class);
    when(element.getId()).thenReturn("remote-1");
    when(element.isDisplayed()).thenReturn(true);
    when(element.getRect()).thenReturn(new Rectangle(1, 2, 4, 3));
    when(browser.findElement("//h1")).thenReturn(element);
    when(device.findElement("//h1")).thenReturn(element);
    return element;
  }

  private String findHandle(String sessionPath) {
    return json(FIND)
        .post(sessionPath + "/element/find")
        .then()
        .statusCode(200)
        .extract()
        .path("element_handle");
  }

  private String session(String browserType) {
    return "/v1/sessions/" + createSession(browserType);
  }

  // ---------- Find ----------

  @Test
  void findReturnsElementState() {
    WebElement element = element();
    when(browser.extractAttributes(element)).thenReturn(Map.of("class", "title"));

    json(FIND)
        .post(session("CHROME") + "/element/find")
        .then()
        .statusCode(200)
        .body("found", equalTo(true))
        .body("displayed", equalTo(true))
        .body("attributes.class", equalTo("title"))
        .body("rect.width", equalTo(3));
  }

  @Test
  void findOnUnknownSessionIs404() {
    json(FIND)
        .post("/v1/sessions/" + UUID.randomUUID() + "/element/find")
        .then()
        .statusCode(404)
        .body("error.code", equalTo("session_not_found"));
  }

  // ---------- Action ----------

  /** `Actions` needs a driver that is {@link Interactive}. */
  private WebDriver interactiveDriver() {
    WebDriver interactive =
        mock(WebDriver.class, withSettings().extraInterfaces(Interactive.class));
    when(browser.getDriver()).thenReturn(interactive);
    return interactive;
  }

  @Test
  void actionWithoutInputReturns204() {
    WebElement element = element();
    String path = session("CHROME");

    json("{\"element_handle\":\"" + findHandle(path) + "\",\"action\":\"click\"}")
        .post(path + "/element/action")
        .then()
        .statusCode(204);
    verify(browser).performAction(element, null, Action.CLICK);
  }

  @Test
  void sendKeysWithoutInputIsValidationFailed() {
    element();
    interactiveDriver();
    doCallRealMethod().when(browser).performAction(any(), any(), any());
    String path = session("CHROME");

    json("{\"element_handle\":\"" + findHandle(path) + "\",\"action\":\"sendKeys\"}")
        .post(path + "/element/action")
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  @Test
  void actionOnMissingHandleIs404() {
    json("{\"element_handle\":\"el_404\",\"action\":\"click\"}")
        .post(session("CHROME") + "/element/action")
        .then()
        .statusCode(404)
        .body("error.code", equalTo("element_handle_not_found"));
  }

  @Test
  void actionOnMobileSessionIs409() {
    json("{\"element_handle\":\"el_1\",\"action\":\"click\"}")
        .post(session("ANDROID") + "/element/action")
        .then()
        .statusCode(409)
        .body("error.code", equalTo("desktop_session_required"));
  }

  // ---------- Touch ----------

  private WebDriver touchDriver() {
    WebDriver touch =
        mock(WebDriver.class, withSettings().extraInterfaces(PerformsTouchActions.class));
    when(device.getDriver()).thenReturn(touch);
    return touch;
  }

  @Test
  void touchWithoutInputReturns204() {
    WebElement element = element();
    String path = session("ANDROID");

    json("{\"element_handle\":\"" + findHandle(path) + "\",\"action\":\"tap\"}")
        .post(path + "/element/touch")
        .then()
        .statusCode(204);
    verify(device).performTouch(element, null, MobileAction.TAP);
  }

  @Test
  void touchSendKeysWithoutInputIsValidationFailed() {
    element();
    touchDriver();
    doCallRealMethod().when(device).performTouch(any(), any(), any());
    String path = session("ANDROID");

    json("{\"element_handle\":\"" + findHandle(path) + "\",\"action\":\"sendKeys\"}")
        .post(path + "/element/touch")
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  @Test
  void touchOnDesktopSessionIs409() {
    json("{\"element_handle\":\"el_1\",\"action\":\"tap\"}")
        .post(session("CHROME") + "/element/touch")
        .then()
        .statusCode(409)
        .body("error.code", equalTo("mobile_session_required"));
  }
}
