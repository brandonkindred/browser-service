package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;

import io.quarkus.test.common.http.TestHTTPResource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A WebSocket client for the rate limit tests. */
abstract class SessionSocketRateLimitTestBase {

  @TestHTTPResource("/v1/ws/sessions")
  URI wsUri;

  /**
   * Sends each command and returns the replies; {@code commands} are frame members after the id.
   */
  List<String> send(String token, List<String> commands) throws Exception {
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
      for (int i = 0; i < commands.size(); i++) {
        socket
            .sendText("{\"type\":\"command\",\"id\":\"" + i + "\"," + commands.get(i) + "}", true)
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
}
