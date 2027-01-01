package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionKind;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionLookup;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.testsupport.TestTokens;
import io.browserservice.api.web.JwtAuthIT;
import io.browserservice.api.ws.push.WatcherCoordinator;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.WebDriver;

/** A connection is usable again after its session ends without its own {@code session.close}. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class SessionUnbindTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final ObjectMapper JSON = new ObjectMapper();

  @Inject SessionRegistry registry;

  @Inject SessionLifecycle lifecycle;

  @Inject WatcherCoordinator watchers;

  @TestHTTPResource("/v1/ws/sessions")
  URI httpUri;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void everyBoundConnectionCanAttachAgain(boolean reaped) throws Exception {
    UUID ended = open();
    UUID next = null;
    try (Client one = new Client();
        Client two = new Client()) {
      assertThat(one.attach(ended).get("ok").asBoolean()).isTrue();
      assertThat(two.attach(ended).get("ok").asBoolean()).isTrue();
      assertThat(watchers.isWatching(ended)).isTrue();

      if (reaped) {
        lifecycle.expire(ended, Instant.now().plus(Duration.ofHours(1)), false);
      } else {
        lifecycle.close(ended, SessionEnded.Reason.CLIENT_CLOSED);
      }

      assertThat(watchers.isWatching(ended)).isFalse();
      String answer = reaped ? "session_expired" : "session_not_bound";
      assertThat(one.send("session.describe", null).at("/error/code").asText()).isEqualTo(answer);
      assertThat(two.send("session.close", null).at("/error/code").asText()).isEqualTo(answer);
      // The test profile allows one session at a time, so the next one opens only now.
      next = open();
      assertThat(one.attach(next).get("ok").asBoolean()).isTrue();
      assertThat(two.attach(next).get("ok").asBoolean()).isTrue();
      assertThat(one.send("session.close", null).get("ok").asBoolean()).isTrue();
      assertThat(one.send("session.describe", null).at("/error/code").asText())
          .isEqualTo("session_not_bound");
    } finally {
      if (next != null) {
        lifecycle.close(next, SessionEnded.Reason.CLIENT_CLOSED);
      }
    }
  }

  @Test
  void lateEventLeavesNewBindingAlone() {
    WsSessionConnections connections = new WsSessionConnections();
    SessionBindings bindings =
        new SessionBindings(connections, mock(WatcherCoordinator.class), mock(SessionStore.class));
    WsConnectionState conn = connection();
    UUID old = UUID.randomUUID();
    UUID current = UUID.randomUUID();
    bindings.bind(conn, current);
    // Still listed under the old session, as if its detach had not happened yet.
    connections.attach(old, conn);

    bindings.onSessionEnded(
        new SessionEnded(
            SessionKind.V1, old, null, SessionEnded.Reason.ORPHANED, Instant.now(), null));

    assertThat(conn.boundSessionId()).isEqualTo(current);
  }

  @Test
  void sessionThatEndedWhileBindingDoesNotStick() {
    SessionStore store = mock(SessionStore.class);
    WatcherCoordinator coordinator = mock(WatcherCoordinator.class);
    UUID id = UUID.randomUUID();
    when(store.lookup(id)).thenReturn(new SessionLookup.Missing());
    WsConnectionState conn = connection();

    new SessionBindings(new WsSessionConnections(), coordinator, store).bind(conn, id);

    assertThat(conn.boundSessionId()).isNull();
    verify(coordinator).onSessionDetached(id, conn);
  }

  private static WsConnectionState connection() {
    return new WsConnectionState(
        ALICE, "c", "ws", new SerialExecutor(Runnable::run), new Semaphore(1));
  }

  private UUID open() {
    Browser browser = mock(Browser.class);
    when(browser.getDriver()).thenReturn(mock(WebDriver.class));
    SessionRecord record =
        SessionRecord.open(
            ALICE, BrowserType.CHROME, Duration.ofMinutes(5), Duration.ofMinutes(30));
    registry.acquirePermit();
    lifecycle.open(
        record, new SessionHandle(record.id(), DriverFactory.StartedDriver.unleased(browser)));
    return record.id();
  }

  private final class Client implements AutoCloseable {
    private final BlockingQueue<String> responses = new LinkedBlockingQueue<>();
    private final WebSocket socket;

    Client() throws Exception {
      Consumer<String> received =
          text -> {
            // Watchers push events too; only responses carry "ok".
            if (text.contains("\"ok\"")) {
              responses.add(text);
            }
          };
      socket =
          HttpClient.newHttpClient()
              .newWebSocketBuilder()
              .subprotocols("bearer", TestTokens.mint("alice"))
              .buildAsync(
                  URI.create(httpUri.toString().replaceFirst("^http", "ws")),
                  new WebSocket.Listener() {
                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(
                        WebSocket ws, CharSequence data, boolean last) {
                      buffer.append(data);
                      if (last) {
                        received.accept(buffer.toString());
                        buffer.setLength(0);
                      }
                      ws.request(1);
                      return null;
                    }
                  })
              .get(5, TimeUnit.SECONDS);
    }

    JsonNode attach(UUID id) throws Exception {
      return send("session.attach", "{\"session_id\":\"" + id + "\"}");
    }

    JsonNode send(String op, String params) throws Exception {
      socket
          .sendText("{\"id\":\"1\",\"op\":\"" + op + "\",\"params\":" + params + "}", true)
          .get(5, TimeUnit.SECONDS);
      String response = responses.poll(10, TimeUnit.SECONDS);
      assertThat(response).isNotNull();
      return JSON.readTree(response);
    }

    @Override
    public void close() {
      socket.abort();
    }
  }
}
