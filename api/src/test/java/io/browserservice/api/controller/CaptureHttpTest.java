package io.browserservice.api.controller;

import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.mockito.Mockito.when;

import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** {@code /v1/capture} and its deferred screenshot over HTTP. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class CaptureHttpTest extends AbstractHttpTest {

  /** A public address literal, so the SSRF guard resolves it without DNS. */
  private static final String PUBLIC_URL = "https://93.184.216.34/";

  @Inject CaptureScreenshotCache cache;

  private static String captureBody(String url) {
    return "{\"url\":\"" + url + "\",\"browser_type\":\"CHROME\"}";
  }

  private static String screenshotPath(Object captureId) {
    return "/v1/capture/" + captureId + "/screenshot";
  }

  @Test
  void capturedScreenshotCanBeFetched() throws Exception {
    byte[] png = ScreenshotsHttpTest.samplePng();
    when(browser.getViewportScreenshot()).thenReturn(ScreenshotPng.from(png));
    when(driver.getCurrentUrl()).thenReturn(PUBLIC_URL);

    String href =
        json(captureBody(PUBLIC_URL))
            .post("/v1/capture")
            .then()
            .statusCode(200)
            .body("current_url", equalTo(PUBLIC_URL))
            .body("screenshot.width", equalTo(2))
            .extract()
            .path("screenshot.href");

    byte[] body =
        authed().get(href).then().statusCode(200).contentType("image/png").extract().asByteArray();
    assertArrayEquals(png, body);
  }

  @Test
  void captureOfInternalAddressIsRejected() {
    json(captureBody("http://127.0.0.1/"))
        .post("/v1/capture")
        .then()
        .statusCode(400)
        .body("error.code", equalTo("ssrf_blocked"));
  }

  @Test
  void unknownCaptureScreenshotIs404() {
    authed()
        .get(screenshotPath(UUID.randomUUID()))
        .then()
        .statusCode(404)
        .body("error.code", equalTo("capture_not_found"));
  }

  @Test
  void expiredCaptureScreenshotIs410() {
    UUID expired = cache.put(new byte[] {1}, 0, 0, Duration.ofSeconds(-1));

    authed()
        .get(screenshotPath(expired))
        .then()
        .statusCode(410)
        .body("error.code", equalTo("capture_expired"));
  }
}
