package io.browserservice.api.openapi;

import static org.junit.jupiter.api.Assertions.fail;

import io.browserservice.api.web.JwtAuthIT;
import io.browserservice.api.ws.CommandCatalog;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Fails when the REST and WebSocket APIs drift apart, so a command cannot be added to one and
 * forgotten in the other. See {@link ApiParity} for what is compared.
 *
 * <p>A new operation goes in {@link #PAIRS} with its counterpart. Only when it is meant to exist on
 * one side does it go in {@link #WEBSOCKET_ONLY} or {@link #REST_ONLY}, with the reason. Entries
 * that stop being true fail the test too.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class ApiParityTest {

  /** WebSocket operation to the REST {@code operationId} that does the same. */
  private static final Map<String, String> PAIRS =
      Map.ofEntries(
          Map.entry("session.create", "createSession"),
          Map.entry("session.describe", "getSession"),
          Map.entry("session.close", "deleteSession"),
          Map.entry("navigation.navigate", "navigate"),
          Map.entry("navigation.source", "getSource"),
          Map.entry("navigation.status", "getPageStatus"),
          Map.entry("screenshot.page", "captureScreenshot"),
          Map.entry("screenshot.element", "captureElementScreenshot"),
          Map.entry("capture.run", "capture"),
          Map.entry("capture.fetchScreenshot", "getCaptureScreenshot"),
          Map.entry("alert.state", "getAlert"),
          Map.entry("alert.respond", "respondToAlert"),
          Map.entry("script.execute", "executeScript"),
          Map.entry("mouse.move", "moveMouse"),
          Map.entry("element.find", "findElement"),
          Map.entry("element.action", "performElementAction"),
          Map.entry("touch.tap", "performElementTouch"),
          Map.entry("scroll.to", "scroll"),
          Map.entry("viewport.state", "getViewport"),
          Map.entry("dom.remove", "removeDomElement"));

  private static final Map<String, String> WEBSOCKET_ONLY =
      Map.of(
          "session.attach",
          "Binds a connection to an existing session; REST names the session in each request.");

  private static final String WEBDRIVER =
      "Part of the W3C WebDriver proxy, which speaks the WebDriver protocol over HTTP.";

  private static final Map<String, String> REST_ONLY =
      Map.of(
          "healthz",
          "Liveness probe for the platform, which calls it over HTTP.",
          "readyz",
          "Readiness probe for the platform, which calls it over HTTP.",
          "listSessions",
          "A WebSocket connection is bound to one session and has no listing.",
          "wdCreateSession",
          WEBDRIVER,
          "wdDeleteSession",
          WEBDRIVER,
          "wdGetStatus",
          WEBDRIVER);

  @Inject CommandCatalog catalog;

  @Test
  void restAndWebSocketOperationsStayInStep() {
    List<String> problems =
        ApiParity.problems(
            catalog.descriptors(),
            OpenApiDocuments.served(),
            new ApiParity.Listing(PAIRS, WEBSOCKET_ONLY, REST_ONLY));

    if (!problems.isEmpty()) {
      fail(
          "REST and WebSocket have drifted apart ("
              + problems.size()
              + " problem(s)). PAIRS, WEBSOCKET_ONLY and REST_ONLY are in "
              + ApiParityTest.class.getSimpleName()
              + ".java.\n  "
              + String.join("\n  ", problems));
    }
  }
}
