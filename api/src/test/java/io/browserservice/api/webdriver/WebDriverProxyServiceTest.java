package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.looksee.browser.config.SeleniumCredentials;
import com.sun.net.httpserver.HttpServer;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WebDriverProxyServiceTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");

  private WebDriverProxyService service;

  @BeforeEach
  void setUp() {
    service = serviceFor("http://localhost:4444/wd/hub", SeleniumCredentials.none());
  }

  private static WebDriverProxyService serviceFor(String url, SeleniumCredentials credentials) {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(10, 60, 2, 1000),
            new EngineProperties.SeleniumProps(url, 5000, 60000),
            new EngineProperties.AppiumProps("", 0, 0),
            new EngineProperties.BrowserStackProps(
                false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000,
                180000),
            new EngineProperties.WebSocketProps(
                32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 16777216),
            new EngineProperties.SecurityProps(java.util.List.of()));
    SessionRegistry registry = TestSessions.registry(props);
    return new WebDriverProxyService(
        props,
        registry,
        TestSessions.gridLauncher(
            props, registry, new GridPool(props, 1, new SimpleMeterRegistry())),
        org.mockito.Mockito.mock(NavigationPolicy.class),
        credentials,
        TestSessions.noEvents(),
        TestSessions.gridLifecycle(registry));
  }

  @Test
  void requestsToTheGridCarryItsCredential() throws IOException {
    AtomicReference<String> seen = new AtomicReference<>();
    HttpServer grid = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    grid.createContext(
        "/",
        exchange -> {
          seen.set(exchange.getRequestHeaders().getFirst("Authorization"));
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    grid.start();
    try {
      String url = "http://127.0.0.1:" + grid.getAddress().getPort() + "/wd/hub";
      serviceFor(url, new SeleniumCredentials(new String[] {url}, new String[] {"s3cret"}))
          .forwardStatus();
    } finally {
      grid.stop(0);
    }

    assertThat(seen.get())
        .isEqualTo(
            "Basic "
                + Base64.getEncoder()
                    .encodeToString("selenium:s3cret".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void forwardRequiresOwnership() {
    assertThatThrownBy(() -> service.forward("GET", "nonexistent", "url", null, ALICE))
        .isInstanceOf(SessionNotFoundException.class);
  }

  @Test
  void forwardRejectsUnknownSession() {
    assertThatThrownBy(() -> service.forward("GET", "fake-session-id", "url", null, BOB))
        .isInstanceOf(SessionNotFoundException.class);
  }

  @Test
  void findSessionReturnsEmptyForUnknown() {
    assertThat(service.findSession("nonexistent")).isEmpty();
  }

  @Test
  void removeSessionCleansUp() {
    service.removeSession("some-id");
    assertThat(service.findSession("some-id")).isEmpty();
  }

  @Test
  void extractSessionIdParsesW3cResponse() {
    String json =
        "{\"value\":{\"sessionId\":\"abc-123\",\"capabilities\":{\"browserName\":\"chrome\"}}}";
    String sessionId =
        WebDriverProxyService.extractSessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isEqualTo("abc-123");
  }

  @Test
  void extractSessionIdReturnsNullForMalformedJson() {
    String json = "not valid json";
    String sessionId =
        WebDriverProxyService.extractSessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isNull();
  }

  @Test
  void extractSessionIdReturnsNullForMissingField() {
    String json = "{\"value\":{\"capabilities\":{\"browserName\":\"chrome\"}}}";
    String sessionId =
        WebDriverProxyService.extractSessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isNull();
  }

  @Test
  void extractSessionIdReturnsNullForEmptyBody() {
    assertThat(WebDriverProxyService.extractSessionId(null)).isNull();
    assertThat(WebDriverProxyService.extractSessionId(new byte[0])).isNull();
  }

  @Test
  void extractSessionIdIgnoresNestedSessionIdInCapabilities() {
    String json =
        "{\"value\":{\"sessionId\":\"real-id\","
            + "\"capabilities\":{\"sessionId\":\"fake-nested\",\"browserName\":\"chrome\"}}}";
    String sessionId =
        WebDriverProxyService.extractSessionId(json.getBytes(StandardCharsets.UTF_8));
    assertThat(sessionId).isEqualTo("real-id");
  }
}
