package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.looksee.browser.config.SeleniumCredentials;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.UpstreamUnavailableException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class GridClientTest {

  private HttpServer server;

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  private static GridClient client(int readTimeoutMs, SeleniumCredentials credentials) {
    return new GridClient(
        new EngineProperties.SeleniumProps("unused", 2000, readTimeoutMs), credentials);
  }

  private static GridClient client() {
    return client(5000, SeleniumCredentials.none());
  }

  private String serve(HttpHandler handler) throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", handler);
    server.start();
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  private static ProxyResponse response(int status, String body) {
    return new ProxyResponse(status, body.getBytes(StandardCharsets.UTF_8), "application/json");
  }

  @Test
  void sendsTheGridCredential() throws IOException {
    AtomicReference<String> seen = new AtomicReference<>();
    String url =
        serve(
            exchange -> {
              seen.set(exchange.getRequestHeaders().getFirst("Authorization"));
              exchange.sendResponseHeaders(200, -1);
              exchange.close();
            });

    client(5000, new SeleniumCredentials(new String[] {url}, new String[] {"s3cret"}))
        .send(url, "GET", "/status", null);

    assertThat(seen.get())
        .isEqualTo(
            "Basic "
                + Base64.getEncoder()
                    .encodeToString("selenium:s3cret".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void givesUpAfterTheReadTimeout() throws IOException {
    // Takes the request and never answers it.
    String url = serve(exchange -> {});

    assertThatThrownBy(
            () -> client(200, SeleniumCredentials.none()).send(url, "GET", "/status", null))
        .isInstanceOf(UpstreamUnavailableException.class)
        .hasCauseInstanceOf(HttpTimeoutException.class);
  }

  @Test
  void anUnreachableGridIsReportedAsUnavailable() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }

    assertThatThrownBy(
            () -> client().send("http://127.0.0.1:" + closedPort, "GET", "/status", null))
        .isInstanceOf(UpstreamUnavailableException.class)
        .hasMessageStartingWith("grid unreachable");
  }

  @Test
  void anInterruptedRequestKeepsTheThreadInterrupted() throws IOException {
    String url = serve(exchange -> {});
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> client().send(url, "GET", "/status", null))
          .isInstanceOf(UpstreamUnavailableException.class)
          .hasMessage("grid request interrupted");
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void garbageInsteadOfHttpIsReportedAsUnavailable() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      Thread grid =
          new Thread(
              () -> {
                try (var connection = socket.accept()) {
                  connection.getInputStream().read(new byte[1024]);
                  connection.getOutputStream().write("nonsense\r\n\r\n".getBytes());
                } catch (IOException e) {
                  // The client then fails too, which is what the test expects.
                }
              });
      grid.start();

      assertThatThrownBy(
              () ->
                  client()
                      .send("http://127.0.0.1:" + socket.getLocalPort(), "GET", "/status", null))
          .isInstanceOf(UpstreamUnavailableException.class)
          .hasMessageStartingWith("grid unreachable");
    }
  }

  @Test
  void malformedBodyHasNothingToReport() {
    ProxyResponse garbled = response(404, "<html>not json");

    assertThat(GridClient.browserName(garbled.body())).isEmpty();
    assertThat(GridClient.reportsInvalidSession(garbled)).isFalse();
    assertThat(GridClient.reportsNoWindows(response(200, "<html>not json"))).isFalse();
  }

  @Test
  void readsWhatTheGridReports() {
    assertThat(
            GridClient.reportsInvalidSession(
                response(404, "{\"value\":{\"error\":\"invalid session id\"}}")))
        .isTrue();
    assertThat(GridClient.reportsNoWindows(response(200, "{\"value\":[]}"))).isTrue();
    assertThat(GridClient.reportsNoWindows(response(200, "{\"value\":[\"w1\"]}"))).isFalse();
    assertThat(
            GridClient.browserName(
                response(200, "{\"value\":{\"capabilities\":{\"browserName\":\"firefox\"}}}")
                    .body()))
        .isEqualTo("firefox");
  }

  @Test
  void sessionIdParsesW3cResponse() {
    String json =
        "{\"value\":{\"sessionId\":\"abc-123\",\"capabilities\":{\"browserName\":\"chrome\"}}}";
    String sessionId = GridClient.sessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isEqualTo("abc-123");
  }

  @Test
  void sessionIdReturnsNullForMalformedJson() {
    String json = "not valid json";
    String sessionId = GridClient.sessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isNull();
  }

  @Test
  void sessionIdReturnsNullForMissingField() {
    String json = "{\"value\":{\"capabilities\":{\"browserName\":\"chrome\"}}}";
    String sessionId = GridClient.sessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isNull();
  }

  @Test
  void sessionIdReturnsNullForEmptyBody() {
    assertThat(GridClient.sessionId(null)).isNull();
    assertThat(GridClient.sessionId(new byte[0])).isNull();
  }

  @Test
  void sessionIdIgnoresNestedSessionIdInCapabilities() {
    String json =
        "{\"value\":{\"sessionId\":\"real-id\","
            + "\"capabilities\":{\"sessionId\":\"fake-nested\",\"browserName\":\"chrome\"}}}";
    String sessionId = GridClient.sessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isEqualTo("real-id");
  }
}
