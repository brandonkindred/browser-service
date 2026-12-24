package io.browserservice.api.controller;

import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.looksee.browser.ScreenshotPng;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebElement;

/** Page and element screenshot endpoints, binary and base64, over HTTP. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class ScreenshotsHttpTest extends AbstractHttpTest {

  private static final String BINARY = "{\"strategy\":\"VIEWPORT\"}";
  private static final String BASE64 = "{\"strategy\":\"VIEWPORT\",\"encoding\":\"BASE64\"}";

  private String session() {
    return "/v1/sessions/" + createSession("CHROME");
  }

  private static BufferedImage image() {
    return new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
  }

  static byte[] samplePng() throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    javax.imageio.ImageIO.write(image(), "png", bytes);
    return bytes.toByteArray();
  }

  private String elementHandle(String sessionPath) throws Exception {
    WebElement element = mock(WebElement.class);
    when(browser.findElement("//h1")).thenReturn(element);
    when(browser.getElementScreenshot(element)).thenReturn(image());
    return json("{\"xpath\":\"//h1\"}")
        .post(sessionPath + "/element/find")
        .then()
        .statusCode(200)
        .extract()
        .path("element_handle");
  }

  // ---------- Page ----------

  @Test
  void pageScreenshotReturnsPngBytes() throws Exception {
    byte[] png = samplePng();
    when(browser.getViewportScreenshot()).thenReturn(ScreenshotPng.from(png));

    byte[] body =
        json(BINARY)
            .accept("image/png")
            .post(session() + "/screenshot")
            .then()
            .statusCode(200)
            .contentType("image/png")
            .extract()
            .asByteArray();
    assertArrayEquals(png, body);
  }

  @Test
  void pageScreenshotReturnsBase64Json() throws Exception {
    byte[] png = samplePng();
    when(browser.getViewportScreenshot()).thenReturn(ScreenshotPng.from(png));

    json(BASE64)
        .accept("application/json")
        .post(session() + "/screenshot")
        .then()
        .statusCode(200)
        .contentType("application/json")
        .body("image_base64", equalTo(Base64.getEncoder().encodeToString(png)))
        .body("width", equalTo(2))
        .body("height", equalTo(2));
  }

  @Test
  void base64OfUnparseableBytesReportsZeroSize() throws Exception {
    when(browser.getViewportScreenshot()).thenReturn(new ScreenshotPng(new byte[] {1, 2, 3}, 0, 0));

    json(BASE64).post(session() + "/screenshot").then().statusCode(200).body("width", equalTo(0));
  }

  @Test
  void pageScreenshotWithoutStrategyIs400() {
    json("{}")
        .post(session() + "/screenshot")
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  // ---------- Element ----------

  @Test
  void elementScreenshotReturnsPngBytes() throws Exception {
    String path = session();

    json("{\"element_handle\":\"" + elementHandle(path) + "\"}")
        .accept("image/png")
        .post(path + "/element/screenshot")
        .then()
        .statusCode(200)
        .contentType("image/png");
  }

  @Test
  void elementScreenshotReturnsBase64Json() throws Exception {
    String path = session();

    json("{\"element_handle\":\"" + elementHandle(path) + "\",\"encoding\":\"BASE64\"}")
        .accept("application/json")
        .post(path + "/element/screenshot")
        .then()
        .statusCode(200)
        .body("width", equalTo(2));
  }

  @Test
  void elementScreenshotOfUnknownSessionIs404() {
    json("{\"element_handle\":\"el_1\"}")
        .post("/v1/sessions/" + UUID.randomUUID() + "/element/screenshot")
        .then()
        .statusCode(404)
        .body("error.code", equalTo("session_not_found"));
  }
}
