package io.browserservice.api.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.browserservice.api.testsupport.TestTokens;
import io.browserservice.api.ws.CommandCatalog;
import io.quarkus.arc.Arc;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.response.Response;
import jakarta.enterprise.context.spi.Context;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Sends the same invalid request over REST and the WebSocket and compares the two errors. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class RequestValidationParityTest extends AbstractHttpTest {

  @TestHTTPResource("/v1/ws/sessions")
  URI wsEndpoint;

  @Inject ObjectMapper mapper;

  /**
   * Operation, REST path ({@code {id}} is a live session), request and the expected fields. A null
   * request means an empty body and omitted params.
   */
  static Stream<Arguments> invalidRequests() {
    String s = "/v1/sessions/{id}";
    return Stream.of(
        Arguments.of("session.create", "/v1/sessions", "{}", "browserType"),
        Arguments.of(
            "session.create",
            "/v1/sessions",
            "{\"browser_type\":\"CHROME\",\"idle_ttl_seconds\":0}",
            "idleTtlSeconds"),
        Arguments.of("navigation.navigate", s + "/navigate", "{\"timeout_ms\":0}", "timeoutMs,url"),
        Arguments.of("screenshot.page", s + "/screenshot", "{}", "strategy"),
        Arguments.of("screenshot.element", s + "/element/screenshot", "{}", "elementHandle"),
        Arguments.of("capture.run", "/v1/capture", "{}", "browserType,url"),
        Arguments.of("alert.respond", s + "/alert/respond", "{}", "choice"),
        Arguments.of("script.execute", s + "/execute", "{\"script\":\" \"}", "script"),
        Arguments.of("mouse.move", s + "/mouse/move", "{}", "mode"),
        Arguments.of("mouse.move", s + "/mouse/move", "{\"mode\":\"TO_NON_INTERACTIVE\"}", ""),
        Arguments.of("element.find", s + "/element/find", "{}", "xpath"),
        Arguments.of("element.action", s + "/element/action", "{}", "action,elementHandle"),
        Arguments.of("touch.tap", s + "/element/touch", "{}", "action,elementHandle"),
        Arguments.of("scroll.to", s + "/scroll", "{}", "mode"),
        Arguments.of("scroll.to", s + "/scroll", "{\"mode\":\"DOWN_PERCENT\"}", ""),
        Arguments.of("dom.remove", s + "/dom/remove", "{}", "preset"),
        Arguments.of("dom.remove", s + "/dom/remove", "{\"preset\":\"BY_CLASS\"}", ""),
        // Unreadable requests carry no field names on either API.
        Arguments.of("scroll.to", s + "/scroll", "{\"mode\":\"SIDEWAYS\"}", ""),
        Arguments.of("script.execute", s + "/execute", "[1]", ""),
        Arguments.of("element.find", s + "/element/find", null, ""),
        Arguments.of("session.create", "/v1/sessions", null, ""),
        Arguments.of("navigation.navigate", s + "/navigate", null, ""));
  }

  @ParameterizedTest
  @MethodSource("invalidRequests")
  void sameErrorCodeAndFieldsOnBothApis(String op, String path, String request, String fields)
      throws Exception {
    boolean bound = path.contains("{id}");
    String sessionId = bound ? createSession("CHROME") : null;
    var spec = authed().contentType("application/json");
    if (request != null) {
      spec.body(request);
    }
    Response rest = spec.post(bound ? path.replace("{id}", sessionId) : path);
    JsonNode restError = mapper.readTree(rest.asString()).path("error");

    JsonNode wsError;
    try (Client ws = new Client()) {
      if (bound) {
        ws.send("session.attach", "{\"session_id\":\"" + sessionId + "\"}");
      }
      wsError = ws.send(op, request).path("error");
    }

    assertThat(rest.statusCode()).as(rest.asString()).isEqualTo(400);
    assertThat(restError.path("code").asText()).isEqualTo("validation_failed");
    assertThat(wsError.path("code").asText()).as(wsError.toString()).isEqualTo("validation_failed");
    assertThat(fieldNames(restError))
        .isEqualTo(fieldNames(wsError))
        .isEqualTo(fields.isEmpty() ? List.of() : List.of(fields.split(",")));
  }

  @Test
  void malformedCaptureIdIsTheSameOnBothApis() throws Exception {
    Response rest = authed().get("/v1/capture/nope/screenshot");
    JsonNode restError = mapper.readTree(rest.asString()).path("error");
    JsonNode wsError;
    try (Client ws = new Client()) {
      wsError = ws.send("capture.fetchScreenshot", "{\"capture_id\":\"nope\"}").path("error");
    }

    assertThat(rest.statusCode()).isEqualTo(400);
    assertThat(restError.path("code")).isEqualTo(wsError.path("code"));
    assertThat(restError.path("details")).isEqualTo(wsError.path("details"));
    assertThat(fieldNames(restError)).containsExactly("capture_id");
  }

  @Test
  void attachWithoutSessionIdNamesTheField() throws Exception {
    try (Client ws = new Client()) {
      JsonNode error = ws.send("session.attach", "{}").path("error");

      assertThat(error.path("message").asText()).isEqualTo("session_id is required");
      assertThat(fieldNames(error)).containsExactly("session_id");
    }
  }

  @Test
  void catalogIsBuiltAtStartup() {
    Bean<?> bean = Arc.container().beanManager().getBeans(CommandCatalog.class).iterator().next();
    Context singletons = Arc.container().getActiveContext(Singleton.class);

    assertThat(singletons.get(bean)).isNotNull();
  }

  private static List<String> fieldNames(JsonNode error) {
    List<String> names = new ArrayList<>();
    error.path("details").path("fields").fieldNames().forEachRemaining(names::add);
    names.sort(null);
    return names;
  }

  private final class Client implements AutoCloseable, WebSocket.Listener {
    private final LinkedBlockingQueue<String> frames = new LinkedBlockingQueue<>();
    private final StringBuilder partial = new StringBuilder();
    private final WebSocket socket;

    Client() throws Exception {
      socket =
          HttpClient.newHttpClient()
              .newWebSocketBuilder()
              .subprotocols("bearer", TestTokens.mint(subject))
              .buildAsync(URI.create(wsEndpoint.toString().replaceFirst("^http", "ws")), this)
              .get(5, TimeUnit.SECONDS);
    }

    JsonNode send(String op, String params) throws Exception {
      String frame =
          "{\"type\":\"command\",\"id\":\"c\",\"op\":\""
              + op
              + "\""
              + (params == null ? "" : ",\"params\":" + params)
              + "}";
      socket.sendText(frame, true).get(5, TimeUnit.SECONDS);
      // Watchers may push events between responses.
      while (true) {
        String text = frames.poll(5, TimeUnit.SECONDS);
        assertThat(text).as("response to " + op).isNotNull();
        JsonNode node = mapper.readTree(text);
        if ("c".equals(node.path("id").asText())) {
          return node;
        }
      }
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
      partial.append(data);
      if (last) {
        frames.add(partial.toString());
        partial.setLength(0);
      }
      webSocket.request(1);
      return null;
    }

    @Override
    public void close() {
      socket.abort();
    }
  }
}
