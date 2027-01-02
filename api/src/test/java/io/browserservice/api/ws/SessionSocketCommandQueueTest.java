package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.browserservice.api.audit.ClientAddress;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.gateway.CommandRateLimit;
import io.browserservice.api.ws.push.WatcherCoordinator;
import io.quarkus.websockets.next.CloseReason;
import io.quarkus.websockets.next.OpenConnections;
import io.quarkus.websockets.next.WebSocketConnection;
import io.smallrye.jwt.auth.principal.JWTParser;
import io.smallrye.mutiny.Uni;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Unit tests for how {@link SessionSocket} queues commands onto the shared pool. */
class SessionSocketCommandQueueTest {

  private static final int DEPTH = 2;

  private final ExecutorService pool = Executors.newFixedThreadPool(2);
  private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
  private final CommandDispatcher dispatcher = mock(CommandDispatcher.class);
  private final WebSocketConnection connection =
      mock(WebSocketConnection.class, RETURNS_DEEP_STUBS);
  private final List<String> sent = new CopyOnWriteArrayList<>();
  private final List<String> dispatched = new CopyOnWriteArrayList<>();
  private final CountDownLatch started = new CountDownLatch(1);
  private final CountDownLatch release = new CountDownLatch(1);
  private SessionSocket socket;

  @BeforeEach
  void setUp() throws Exception {
    JWTParser jwtParser = mock(JWTParser.class);
    JsonWebToken jwt = mock(JsonWebToken.class);
    when(jwt.getClaim("tenant_id")).thenReturn("tenant");
    when(jwt.getSubject()).thenReturn("alice");
    when(jwtParser.parse(any())).thenReturn(jwt);
    when(connection.handshakeRequest().header(anyString())).thenReturn("bearer, token");
    when(connection.id()).thenReturn("ws-1");
    when(connection.sendText(anyString()))
        .thenAnswer(
            inv -> {
              sent.add(inv.getArgument(0));
              return Uni.createFrom().voidItem();
            });
    OpenConnections openConnections = mock(OpenConnections.class);
    when(openConnections.findByConnectionId("ws-1")).thenReturn(Optional.of(connection));
    when(dispatcher.dispatch(any(), anyString(), any()))
        .thenAnswer(
            inv -> {
              dispatched.add(inv.getArgument(1));
              started.countDown();
              release.await(5, TimeUnit.SECONDS);
              return new DispatchResult.Json(null);
            });
    socket =
        new SessionSocket(
            dispatcher,
            new ObjectMapper(),
            scheduler,
            pool,
            mock(WatcherCoordinator.class),
            props(),
            connection,
            openConnections,
            jwtParser,
            new ClientAddress(1),
            new CommandGateway(mock(CommandRateLimit.class)));
    socket.onOpen();
  }

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
    scheduler.shutdownNow();
  }

  @Test
  void rejectsBeyondQueueDepthAndReleasesPermitsAfterwards() throws Exception {
    socket.onTextMessage(command("a"));
    socket.onTextMessage(command("b"));
    socket.onTextMessage(command("c"));

    assertThat(sent).singleElement().asString().contains("command_queue_full");

    release.countDown();
    verify(connection, timeout(5000).times(3)).sendText(anyString());
    drainPool();
    socket.onTextMessage(command("d"));
    verify(connection, timeout(5000).times(4)).sendText(anyString());
    assertThat(dispatched).containsExactly("a", "b", "d");
  }

  @Test
  void closeDropsQueuedCommands() throws Exception {
    socket.onTextMessage(command("a"));
    socket.onTextMessage(command("b"));
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

    socket.onClose();
    drainPool();

    assertThat(dispatched).containsExactly("a");
  }

  @Test
  void stalledSendClosesTheConnectionAndDropsQueuedCommands() throws Exception {
    when(connection.sendText(anyString())).thenReturn(Uni.createFrom().nothing());
    socket.onTextMessage(command("a"));
    socket.onTextMessage(command("b"));

    release.countDown();

    ArgumentCaptor<CloseReason> reason = ArgumentCaptor.forClass(CloseReason.class);
    verify(connection, timeout(5000)).close(reason.capture());
    assertThat(reason.getValue().getCode()).isEqualTo(SessionSocket.SEND_TIMEOUT_CODE);
    drainPool();
    assertThat(dispatched).containsExactly("a");
  }

  @Test
  void writeLockHeldPastTheSendLimitClosesTheConnection() throws Exception {
    ArgumentCaptor<WsConnectionState> conn = ArgumentCaptor.forClass(WsConnectionState.class);
    socket.onTextMessage(command("a"));
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
    verify(dispatcher).dispatch(conn.capture(), anyString(), any());

    // Stands in for a watcher push stuck on a client that has stopped reading.
    conn.getValue().writeLock().lock();
    try {
      release.countDown();
      ArgumentCaptor<CloseReason> reason = ArgumentCaptor.forClass(CloseReason.class);
      verify(connection, timeout(5000)).close(reason.capture());
      assertThat(reason.getValue().getCode()).isEqualTo(SessionSocket.SEND_TIMEOUT_CODE);
      drainPool();
    } finally {
      conn.getValue().writeLock().unlock();
    }
  }

  /** Waits until both workers are idle, i.e. every previously submitted step has finished. */
  private void drainPool() throws Exception {
    CountDownLatch both = new CountDownLatch(2);
    Runnable meet =
        () -> {
          both.countDown();
          try {
            both.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        };
    pool.submit(meet);
    pool.submit(meet);
    assertThat(both.await(5, TimeUnit.SECONDS)).isTrue();
  }

  private static String command(String op) {
    return "{\"type\":\"command\",\"id\":\"" + op + "\",\"op\":\"" + op + "\"}";
  }

  private static EngineProperties props() {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, 5, 5000),
        new EngineProperties.SeleniumProps("", 0, 0),
        new EngineProperties.AppiumProps("", 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            DEPTH, 300, 64, 200, false, 250, false, 1000, false, 2000, 1024),
        new EngineProperties.SecurityProps(List.of()));
  }
}
