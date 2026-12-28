package io.browserservice.api.controller;

import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.testsupport.TestTokens;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** {@code /v1/capture} and its deferred screenshot over HTTP. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class CaptureHttpTest extends AbstractHttpTest {

  /** A public address literal, so the SSRF guard resolves it without DNS. */
  private static final String PUBLIC_URL = "https://93.184.216.34/";

  @Inject CaptureScreenshotCache cache;

  @TestHTTPResource("/v1/ws/sessions")
  URI wsEndpoint;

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
    UUID expired =
        cache.put(
            CallerId.of(TestTokens.DEFAULT_TENANT, subject),
            new byte[] {1},
            0,
            0,
            Duration.ofSeconds(-1));

    authed()
        .get(screenshotPath(expired))
        .then()
        .statusCode(410)
        .body("error.code", equalTo("capture_expired"));
  }

  @Test
  void anotherCallersCaptureIsTheSame404AsAnUnknownOne() throws Exception {
    String href = capture(ScreenshotsHttpTest.samplePng()).path("screenshot.href");

    authedAs("intruder-" + subject)
        .get(href)
        .then()
        .statusCode(404)
        .body("error.code", equalTo("capture_not_found"));
    authed().get(href).then().statusCode(200);
  }

  @Test
  void base64CaptureIsNotStored() throws Exception {
    when(browser.getViewportScreenshot())
        .thenReturn(ScreenshotPng.from(ScreenshotsHttpTest.samplePng()));
    when(driver.getCurrentUrl()).thenReturn(PUBLIC_URL);
    long before = cache.sizeBytes();

    String captureId =
        json("{\"url\":\"" + PUBLIC_URL + "\",\"browser_type\":\"CHROME\",\"encoding\":\"BASE64\"}")
            .post("/v1/capture")
            .then()
            .statusCode(200)
            .extract()
            .path("capture_id");

    assertEquals(before, cache.sizeBytes());
    authed()
        .get(screenshotPath(captureId))
        .then()
        .statusCode(404)
        .body("error.code", equalTo("capture_not_found"));
  }

  @Test
  void webSocketFetchIsLimitedToTheOwner() throws Exception {
    byte[] png = ScreenshotsHttpTest.samplePng();
    String captureId = capture(png).path("capture_id");
    String command =
        "{\"type\":\"command\",\"id\":\"c\",\"op\":\"capture.fetchScreenshot\","
            + "\"params\":{\"capture_id\":\""
            + captureId
            + "\"}}";

    try (Frames owner = new Frames(subject);
        Frames intruder = new Frames("intruder-" + subject)) {
      intruder.send(command);
      assertTrue(intruder.text().contains("capture_not_found"));

      owner.send(command);
      assertTrue(owner.text().contains("image/png"));
      assertArrayEquals(png, owner.binary.get(5, TimeUnit.SECONDS));
    }
  }

  private ExtractableResponse<Response> capture(byte[] png) throws Exception {
    when(browser.getViewportScreenshot()).thenReturn(ScreenshotPng.from(png));
    when(driver.getCurrentUrl()).thenReturn(PUBLIC_URL);
    return json(captureBody(PUBLIC_URL)).post("/v1/capture").then().statusCode(200).extract();
  }

  /** A WebSocket connection that keeps the text frames and the first binary message. */
  private final class Frames implements AutoCloseable, WebSocket.Listener {
    private final LinkedBlockingQueue<String> texts = new LinkedBlockingQueue<>();
    private final CompletableFuture<byte[]> binary = new CompletableFuture<>();
    private final StringBuilder partialText = new StringBuilder();
    private final ByteArrayOutputStream partialBinary = new ByteArrayOutputStream();
    private final WebSocket socket;

    Frames(String who) throws Exception {
      socket =
          HttpClient.newHttpClient()
              .newWebSocketBuilder()
              .subprotocols("bearer", TestTokens.mint(who))
              .buildAsync(URI.create(wsEndpoint.toString().replaceFirst("^http", "ws")), this)
              .get(5, TimeUnit.SECONDS);
    }

    void send(String frame) throws Exception {
      socket.sendText(frame, true).get(5, TimeUnit.SECONDS);
    }

    String text() throws InterruptedException {
      String text = texts.poll(5, TimeUnit.SECONDS);
      assertNotNull(text);
      return text;
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
      partialText.append(data);
      if (last) {
        texts.add(partialText.toString());
        partialText.setLength(0);
      }
      ws.request(1);
      return null;
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
      byte[] chunk = new byte[data.remaining()];
      data.get(chunk);
      partialBinary.writeBytes(chunk);
      if (last) {
        binary.complete(partialBinary.toByteArray());
      }
      ws.request(1);
      return null;
    }

    @Override
    public void close() {
      socket.abort();
    }
  }
}
