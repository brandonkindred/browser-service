package io.browserservice.api.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Point;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.interactions.MoveTargetOutOfBoundsException;
import org.openqa.selenium.remote.UnreachableBrowserException;

/** Navigation, scroll, viewport, DOM, script and mouse endpoints over HTTP. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class PageOperationsHttpTest extends AbstractHttpTest {

  /** A public address literal, so the SSRF guard resolves it without DNS. */
  private static final String PUBLIC_URL = "https://93.184.216.34/";

  private String path(String suffix) {
    return "/v1/sessions/" + createSession("CHROME") + suffix;
  }

  private static String unknown(String suffix) {
    return "/v1/sessions/" + UUID.randomUUID() + suffix;
  }

  // ---------- Navigation ----------

  @Test
  void navigateReturnsLoaded() {
    when(driver.getCurrentUrl()).thenReturn(PUBLIC_URL);
    json("{\"url\":\"" + PUBLIC_URL + "\"}")
        .post(path("/navigate"))
        .then()
        .statusCode(200)
        .body("status", equalTo("LOADED"))
        .body("current_url", equalTo(PUBLIC_URL));
    verify(browser).navigateTo(PUBLIC_URL);
  }

  @Test
  void navigateToInternalAddressIsRejected() {
    json("{\"url\":\"http://127.0.0.1/\"}")
        .post(path("/navigate"))
        .then()
        .statusCode(400)
        .body("error.code", equalTo("ssrf_blocked"));
  }

  @Test
  void sourceReturnsHtml() {
    when(browser.getSource()).thenReturn("<html/>");
    authed().get(path("/source")).then().statusCode(200).body("source", equalTo("<html/>"));
  }

  @Test
  void sourceOfUnknownSessionIs404() {
    authed()
        .get(unknown("/source"))
        .then()
        .statusCode(404)
        .body("error.code", equalTo("session_not_found"));
  }

  /** JAX-RS treats a path parameter that does not convert as an unmatched route. */
  @Test
  void sourceWithInvalidUuidIs404() {
    authed()
        .get("/v1/sessions/not-a-uuid/source")
        .then()
        .statusCode(404)
        .body("error.code", equalTo("route_not_found"));
  }

  @Test
  void statusReports503Flag() {
    when(browser.getSource()).thenReturn("<html/>");
    authed().get(path("/status")).then().statusCode(200).body("is503", equalTo(false));
  }

  @Test
  void statusOfUnknownSessionIs404() {
    authed()
        .get(unknown("/status"))
        .then()
        .statusCode(404)
        .body("error.code", equalTo("session_not_found"));
  }

  // ---------- Scroll / Viewport ----------

  @Test
  void scrollReturnsNewOffset() {
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 500));
    json("{\"mode\":\"TO_BOTTOM\"}")
        .post(path("/scroll"))
        .then()
        .statusCode(200)
        .body("y", equalTo(500));
    verify(browser).scrollToBottomOfPage();
  }

  @Test
  void scrollToElementWithoutHandleIs400() {
    json("{\"mode\":\"TO_ELEMENT\"}")
        .post(path("/scroll"))
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  @Test
  void viewportReturnsSizeAndOffset() {
    when(driver.manage().window().getSize()).thenReturn(new Dimension(1000, 800));
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 0));
    authed().get(path("/viewport")).then().statusCode(200).body("viewport.width", equalTo(1000));
  }

  @Test
  void viewportOfUnknownSessionIs404() {
    authed()
        .get(unknown("/viewport"))
        .then()
        .statusCode(404)
        .body("error.code", equalTo("session_not_found"));
  }

  // ---------- DOM / Script / Mouse ----------

  @Test
  void domRemoveReturns204() {
    json("{\"preset\":\"DRIFT_CHAT\"}").post(path("/dom/remove")).then().statusCode(204);
    verify(browser).removeDriftChat();
  }

  @Test
  void domRemoveOnMobileSessionIs409() {
    json("{\"preset\":\"DRIFT_CHAT\"}")
        .post("/v1/sessions/" + createSession("ANDROID") + "/dom/remove")
        .then()
        .statusCode(409)
        .body("error.code", equalTo("desktop_session_required"));
  }

  @Test
  void executeReturnsScriptResult() {
    when(((JavascriptExecutor) driver).executeScript("return 42;")).thenReturn(42L);
    json("{\"script\":\"return 42;\"}")
        .post(path("/execute"))
        .then()
        .statusCode(200)
        .body("result", equalTo(42));
  }

  @Test
  void executeBlankScriptIs400() {
    json("{\"script\":\"\"}")
        .post(path("/execute"))
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  @Test
  void mouseMoveReturns204() {
    json("{\"mode\":\"OUT_OF_FRAME\"}").post(path("/mouse/move")).then().statusCode(204);
    verify(browser).moveMouseOutOfFrame();
  }

  @Test
  void mouseMoveWithoutCoordinatesIs400() {
    json("{\"mode\":\"TO_NON_INTERACTIVE\"}")
        .post(path("/mouse/move"))
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  @Test
  void mouseMoveOutsideViewportIs400() {
    doThrow(new MoveTargetOutOfBoundsException("move target out of bounds"))
        .when(browser)
        .moveMouseOutOfFrame();
    json("{\"mode\":\"OUT_OF_FRAME\"}")
        .post(path("/mouse/move"))
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"))
        .body("error.message", containsString("outside the viewport"));
  }

  @Test
  void failedMouseMoveIsNotReportedAsSuccess() {
    doThrow(new WebDriverException("driver exploded")).when(browser).moveMouseOutOfFrame();
    json("{\"mode\":\"OUT_OF_FRAME\"}")
        .post(path("/mouse/move"))
        .then()
        .statusCode(502)
        .body("error.code", equalTo("webdriver_error"));
  }

  // ---------- Error envelope ----------

  static Stream<Arguments> driverFailures() {
    return Stream.of(
        Arguments.of(new WebDriverException("driver exploded"), 502, "webdriver_error"),
        Arguments.of(new UnreachableBrowserException("gone"), 502, "upstream_unavailable"),
        Arguments.of(new org.openqa.selenium.NoSuchElementException("x"), 404, "element_not_found"),
        Arguments.of(new org.openqa.selenium.TimeoutException("slow"), 408, "upstream_timeout"),
        Arguments.of(
            new org.openqa.selenium.UnhandledAlertException("alert"), 409, "unhandled_alert"),
        Arguments.of(
            new org.openqa.selenium.StaleElementReferenceException("stale"), 409, "stale_element"),
        Arguments.of(new IllegalStateException("wat"), 500, "internal_error"));
  }

  @ParameterizedTest
  @MethodSource("driverFailures")
  void driverFailureMapsToErrorEnvelope(RuntimeException failure, int status, String code) {
    when(browser.getSource()).thenThrow(failure);
    authed().get(path("/source")).then().statusCode(status).body("error.code", equalTo(code));
  }

  @Test
  void multiLineDriverMessageIsCutToItsFirstLine() {
    when(browser.getSource()).thenThrow(new WebDriverException("short message\nwith stacktrace"));
    authed()
        .get(path("/source"))
        .then()
        .statusCode(502)
        .body("error.message", containsString("short message"))
        .body("error.message", not(containsString("with stacktrace")));
  }

  @Test
  void busySessionIs409() {
    String id = createSession("CHROME");
    var lock = registry.get(UUID.fromString(id)).binding().lock();
    lock.lock();
    try {
      authed()
          .get("/v1/sessions/" + id + "/source")
          .then()
          .statusCode(409)
          .body("error.code", equalTo("session_busy"));
    } finally {
      lock.unlock();
    }
  }
}
