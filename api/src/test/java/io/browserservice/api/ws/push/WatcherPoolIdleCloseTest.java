package io.browserservice.api.ws.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.testsupport.TestTokens;
import io.browserservice.api.ws.SerialExecutor;
import io.browserservice.api.ws.SessionSocket;
import io.browserservice.api.ws.WsConnectionState;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.NoAlertPresentException;
import org.openqa.selenium.WebDriver;

/** Hung watcher ticks, more of them than there are scheduler threads, must not delay idle close. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(WatcherPoolIdleCloseTest.Profile.class)
class WatcherPoolIdleCloseTest {

  @Inject SessionStore store;

  private static final int SESSIONS = 4;

  @TestHTTPResource("/v1/ws/sessions")
  URI httpUri;

  @Inject WatcherCoordinator coordinator;
  @Inject SessionRegistry registry;

  @Test
  void idleConnectionClosesOnTimeWhileWatchersAreBlocked() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch blocked = new CountDownLatch(3);
    Set<String> tickThreads = ConcurrentHashMap.newKeySet();
    List<SessionHandle> handles = new ArrayList<>();
    List<WsConnectionState> connections = new ArrayList<>();
    try {
      for (int i = 0; i < SESSIONS; i++) {
        SessionHandle handle = blockingSession(store, release, blocked, tickThreads);
        registry.acquirePermit();
        registry.register(handle);
        handles.add(handle);
        WsConnectionState conn =
            new WsConnectionState(
                CallerId.of("test-tenant", "alice"),
                "blocked-" + i,
                "ws-blocked-" + i,
                new SerialExecutor(Runnable::run),
                new Semaphore(8));
        connections.add(conn);
        coordinator.onSessionAttached(handle.id(), conn);
      }
      // The pool has three workers: all are now stuck, and the fourth session is waiting.
      assertThat(blocked.await(5, TimeUnit.SECONDS)).isTrue();

      CompletableFuture<Integer> closeCode = new CompletableFuture<>();
      HttpClient.newHttpClient()
          .newWebSocketBuilder()
          .subprotocols("bearer", TestTokens.mint("alice"))
          .connectTimeout(Duration.ofSeconds(5))
          .buildAsync(
              URI.create(httpUri.toString().replaceFirst("^http", "ws")),
              new WebSocket.Listener() {
                @Override
                public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
                  closeCode.complete(status);
                  return null;
                }
              })
          .get(5, TimeUnit.SECONDS);

      // Idle limit of 2s, checked every second.
      assertThat(closeCode.get(6, TimeUnit.SECONDS)).isEqualTo(SessionSocket.IDLE_TIMEOUT_CODE);
      assertThat(tickThreads).hasSize(3).allMatch(name -> name.startsWith("ws-watcher-"));
    } finally {
      for (int i = 0; i < connections.size(); i++) {
        coordinator.onSessionDetached(handles.get(i).id(), connections.get(i));
      }
      release.countDown();
      handles.forEach(h -> registry.remove(h.id()));
    }
  }

  private static SessionHandle blockingSession(
      SessionStore store, CountDownLatch release, CountDownLatch blocked, Set<String> tickThreads) {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.switchTo())
        .thenAnswer(
            inv -> {
              tickThreads.add(Thread.currentThread().getName());
              blocked.countDown();
              release.await(30, TimeUnit.SECONDS);
              throw new NoAlertPresentException("released");
            });
    return TestSessions.desktop(
        store,
        browser,
        CallerId.of("test-tenant", "alice"),
        BrowserType.CHROME,
        Duration.ofMinutes(5),
        Duration.ofMinutes(5));
  }

  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      return Map.ofEntries(
          Map.entry("quarkus.datasource.devservices.enabled", "false"),
          Map.entry("quarkus.datasource.db-kind", "h2"),
          Map.entry(
              "quarkus.datasource.jdbc.url",
              "jdbc:h2:mem:watcher-pool-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"),
          Map.entry("quarkus.datasource.username", "sa"),
          Map.entry("quarkus.datasource.password", ""),
          Map.entry("quarkus.flyway.migrate-at-start", "false"),
          Map.entry("quarkus.hibernate-orm.database.generation", "drop-and-create"),
          Map.entry("browserservice.selenium.urls", "http://localhost:4444/wd/hub"),
          Map.entry("browserservice.selenium.replica-capacity", "20"),
          Map.entry("smallrye.jwt.sign.key.location", "/privateKey.jwk"),
          Map.entry("browserservice.web-socket.idle-close-seconds", "2"),
          Map.entry("browserservice.web-socket.watcher-pool-size", "3"),
          Map.entry("browserservice.web-socket.alert-poll-ms", "50"),
          Map.entry("browserservice.web-socket.console-push-enabled", "false"),
          Map.entry("browserservice.web-socket.navigation-push-enabled", "false"));
    }
  }
}
