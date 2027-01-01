package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.testsupport.TestTokens;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** What a caller that sends more WebSocket commands than its limit sees. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(SessionSocketRateLimitTest.Profile.class)
public class SessionSocketRateLimitTest {

  @TestHTTPResource("/v1/ws/sessions")
  URI wsUri;

  @Inject MeterRegistry meters;

  @Test
  void commandsOverTheLimitAreStillDispatched() throws Exception {
    List<String> replies = send(TestTokens.mint("over-the-limit"), 3);

    assertThat(replies).allSatisfy(reply -> assertThat(reply).contains("unknown_op"));
    assertThat(
            meters
                .counter(
                    "bs_ws_rate_limit_exceeded",
                    "caller",
                    TestTokens.DEFAULT_TENANT + ":over-the-limit")
                .count())
        .isEqualTo(2.0);
  }

  private List<String> send(String token, int commands) throws Exception {
    BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    WebSocket socket =
        HttpClient.newHttpClient()
            .newWebSocketBuilder()
            .subprotocols("bearer", token)
            .buildAsync(
                URI.create(wsUri.toString().replaceFirst("^http", "ws")),
                new WebSocket.Listener() {
                  private final StringBuilder text = new StringBuilder();

                  @Override
                  public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                    text.append(data);
                    if (last) {
                      replies.add(text.toString());
                      text.setLength(0);
                    }
                    ws.request(1);
                    return null;
                  }
                })
            .get(10, TimeUnit.SECONDS);
    try {
      List<String> received = new ArrayList<>();
      for (int i = 0; i < commands; i++) {
        socket
            .sendText("{\"type\":\"command\",\"id\":\"" + i + "\",\"op\":\"does.not.exist\"}", true)
            .get(10, TimeUnit.SECONDS);
        String reply = replies.poll(10, TimeUnit.SECONDS);
        assertThat(reply).isNotNull();
        received.add(reply);
      }
      return received;
    } finally {
      socket.abort();
    }
  }

  /** H2, mocked OIDC, and a WebSocket limit of one command. */
  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      Map<String, String> config = new HashMap<>();
      config.put("quarkus.datasource.devservices.enabled", "false");
      config.put("quarkus.datasource.db-kind", "h2");
      config.put(
          "quarkus.datasource.jdbc.url",
          "jdbc:h2:mem:ws-rate-limit;DB_CLOSE_DELAY=-1;MODE=PostgreSQL");
      config.put("quarkus.datasource.username", "sa");
      config.put("quarkus.datasource.password", "");
      config.put("quarkus.flyway.migrate-at-start", "false");
      config.put("quarkus.hibernate-orm.database.generation", "drop-and-create");
      config.put("browserservice.selenium.urls", "http://localhost:4444/wd/hub");
      config.put("smallrye.jwt.sign.key.location", "/privateKey.jwk");
      config.put("browserservice.rate-limit.web-socket.requests-per-minute", "1");
      config.put("browserservice.rate-limit.web-socket.burst", "1");
      return config;
    }
  }
}
