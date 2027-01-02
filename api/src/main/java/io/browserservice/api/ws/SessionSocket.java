package io.browserservice.api.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.browserservice.api.audit.ClientAddress;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.ErrorDetail;
import io.browserservice.api.error.CallerUnidentifiedException;
import io.browserservice.api.error.CommandQueueFullException;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.error.ScreenshotTooLargeException;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.UnknownFrameTypeException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.gateway.Exchange;
import io.browserservice.api.session.CallerClaims;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.ws.dto.BinaryHeaderFrame;
import io.browserservice.api.ws.dto.CommandFrame;
import io.browserservice.api.ws.dto.ResponseFrame;
import io.browserservice.api.ws.push.WatcherCoordinator;
import io.quarkus.websockets.next.CloseReason;
import io.quarkus.websockets.next.OnClose;
import io.quarkus.websockets.next.OnError;
import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.OnTextMessage;
import io.quarkus.websockets.next.OpenConnections;
import io.quarkus.websockets.next.WebSocket;
import io.quarkus.websockets.next.WebSocketConnection;
import io.smallrye.common.annotation.Blocking;
import io.smallrye.jwt.auth.principal.JWTParser;
import io.smallrye.jwt.auth.principal.ParseException;
import io.vertx.core.buffer.Buffer;
import jakarta.enterprise.context.SessionScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Quarkus {@code @WebSocket} endpoint at {@code /v1/ws/sessions}. One bean instance per WS
 * connection ({@link SessionScoped}); state for the connection lives on this bean and inside the
 * {@link WsConnectionState} POJO held by it.
 *
 * <p>Handshake authentication runs in {@link CallerIdUpgradeCheck} (HTTP 401 on missing or invalid
 * JWT in the {@code Sec-WebSocket-Protocol} subprotocol). A token that parses but lacks the
 * required {@code sub} / {@code tenant_id} claims is rejected here in {@link #onOpen} with WS close
 * code 4401 — should be unreachable in practice since the upgrade check enforces both.
 */
@WebSocket(path = "/v1/ws/sessions")
@SessionScoped
public class SessionSocket {

  public static final int CALLER_UNIDENTIFIED = 4401;
  public static final int SESSION_FORBIDDEN_CODE = 4403;
  public static final int IDLE_TIMEOUT_CODE = 4408;
  public static final int SEND_TIMEOUT_CODE = 1008;

  private static final Logger log = LoggerFactory.getLogger(SessionSocket.class);

  private final CommandDispatcher dispatcher;
  private final ObjectMapper mapper;
  private final ScheduledExecutorService scheduler;
  private final ExecutorService commandPool;
  private final WatcherCoordinator watchers;
  private final EngineProperties.WebSocketProps props;
  private final WebSocketConnection connection;
  private final OpenConnections openConnections;
  private final JWTParser jwtParser;
  private final ClientAddress clientAddress;
  private final CommandGateway gateway;

  private WsConnectionState state;
  private ScheduledFuture<?> watchdog;
  private String tokenId;
  private String clientIp;
  private String forwardedFor;

  @Inject
  public SessionSocket(
      CommandDispatcher dispatcher,
      ObjectMapper mapper,
      @Named("webSocketScheduler") ScheduledExecutorService webSocketScheduler,
      @Named("webSocketCommandPool") ExecutorService webSocketCommandPool,
      WatcherCoordinator watchers,
      EngineProperties props,
      WebSocketConnection connection,
      OpenConnections openConnections,
      JWTParser jwtParser,
      ClientAddress clientAddress,
      CommandGateway gateway) {
    this.dispatcher = dispatcher;
    this.mapper = mapper;
    this.scheduler = webSocketScheduler;
    this.commandPool = webSocketCommandPool;
    this.watchers = watchers;
    this.props = props.webSocket();
    this.connection = connection;
    this.openConnections = openConnections;
    this.jwtParser = jwtParser;
    this.clientAddress = clientAddress;
    this.gateway = gateway;
  }

  @OnOpen
  public void onOpen() {
    String rawSubprotocols =
        connection.handshakeRequest().header(CallerIdUpgradeCheck.SUBPROTOCOL_HEADER);
    String token = CallerIdUpgradeCheck.extractBearerToken(rawSubprotocols);
    CallerId caller;
    try {
      JsonWebToken jwt = jwtParser.parse(token);
      caller = CallerClaims.callerOf(jwt);
      this.tokenId = jwt.getTokenID();
    } catch (ParseException | CallerUnidentifiedException e) {
      // Should be unreachable: CallerIdUpgradeCheck rejected the upgrade if
      // either the JWT was invalid or the required claims were missing. Treat
      // a reachable failure here as defence-in-depth and close with 4401.
      log.debug("rejecting WS handshake post-upgrade: {}", e.toString());
      safeClose(new CloseReason(CALLER_UNIDENTIFIED, "caller_unidentified"));
      return;
    }

    this.forwardedFor = connection.handshakeRequest().header("X-Forwarded-For");
    this.clientIp = clientAddress.resolve(forwardedFor, null);

    String connectionId = UUID.randomUUID().toString();
    this.state =
        new WsConnectionState(
            caller,
            connectionId,
            connection.id(),
            new SerialExecutor(commandPool),
            new Semaphore(props.commandQueueDepth()));

    long idleNanos = TimeUnit.SECONDS.toNanos(props.idleCloseSeconds());
    final WsConnectionState localState = this.state;
    this.watchdog =
        scheduler.scheduleAtFixedRate(
            () -> {
              // Any uncaught throw cancels future ticks (scheduleAtFixedRate contract), so
              // swallow transient failures here — safeCloseLive already try/catches close
              // failures, but defend against an unexpected NPE/RuntimeException on the
              // lookup path so idle enforcement keeps retrying on the next tick.
              try {
                if (System.nanoTime() - localState.lastActivityNanos() > idleNanos) {
                  safeCloseLive(localState, new CloseReason(IDLE_TIMEOUT_CODE, "idle_timeout"));
                }
              } catch (Throwable t) {
                log.debug("idle watchdog tick threw: {}", t.toString());
              }
            },
            1,
            1,
            TimeUnit.SECONDS);

    log.debug("ws established connectionId={} caller={}", connectionId, caller);
  }

  @OnTextMessage
  @Blocking
  public void onTextMessage(String payload) {
    WsConnectionState conn = this.state;
    if (conn == null) {
      safeClose(new CloseReason(1011, "no_state"));
      return;
    }
    conn.touchActivity();

    if (!conn.queue().tryAcquire()) {
      CommandFrame parsed = tryParse(payload);
      String cmdId = parsed == null ? null : parsed.id();
      ErrorDetail busy = gateway.refusal(new CommandQueueFullException(props.commandQueueDepth()));
      writeFrame(conn, ResponseFrame.failure(cmdId, busy));
      return;
    }

    try {
      conn.commands()
          .execute(
              () -> {
                try {
                  dispatch(conn, payload);
                } finally {
                  conn.queue().release();
                }
              });
    } catch (RejectedExecutionException e) {
      // The connection closed under us, or the application is stopping.
      conn.queue().release();
      log.debug("ws command dropped connectionId={}: {}", conn.connectionId(), e.toString());
    }
  }

  private void dispatch(WsConnectionState conn, String payload) {
    gateway.run(
        new CommandGateway.Origin(conn.caller(), tokenId, clientIp, forwardedFor),
        new FrameExchange(conn, payload));
  }

  /** One text frame: how it is read, run and answered on this connection. */
  private final class FrameExchange implements Exchange<DispatchResult> {

    private final WsConnectionState conn;
    private final String payload;
    private CommandFrame frame;

    FrameExchange(WsConnectionState conn, String payload) {
      this.conn = conn;
      this.payload = payload;
    }

    @Override
    @SuppressWarnings("PMD.AvoidCatchingGenericException")
    public void read() {
      try {
        frame = mapper.readValue(payload, CommandFrame.class);
      } catch (Exception e) {
        throw new ValidationFailedException(
            "malformed command frame: " + ErrorMapper.safeMessage(e), e);
      }
      if (frame.type() != null && !CommandFrame.TYPE.equals(frame.type())) {
        throw new UnknownFrameTypeException(frame.type());
      }
    }

    @Override
    public DispatchResult execute() throws Exception {
      DispatchResult result = dispatcher.dispatch(conn, frame.op(), frame.params());
      if (result instanceof DispatchResult.Binary bin
          && bin.bytes().length > props.maxBinaryFrameBytes()) {
        throw new ScreenshotTooLargeException(bin.bytes().length, props.maxBinaryFrameBytes());
      }
      return result;
    }

    @Override
    public void answer(DispatchResult result) {
      switch (result) {
        case DispatchResult.Json json ->
            writeFrame(conn, ResponseFrame.success(frame.id(), json.value()));
        case DispatchResult.Binary bin -> writeBinaryPair(conn, frame.id(), bin);
      }
    }

    @Override
    public void fail(ErrorDetail error) {
      writeFrame(conn, ResponseFrame.failure(frame == null ? null : frame.id(), error));
    }

    @Override
    public void forbid(SessionForbiddenException refusal) {
      log.info("ws ownership mismatch caller={} sessionId={}", conn.caller(), refusal.sessionId());
      safeCloseLive(conn, new CloseReason(SESSION_FORBIDDEN_CODE, "session_forbidden"));
    }
  }

  @OnClose
  public void onClose() {
    if (watchdog != null) {
      watchdog.cancel(false);
      watchdog = null;
    }
    WsConnectionState conn = this.state;
    this.state = null;
    if (conn != null) {
      UUID bound = conn.boundSessionId();
      if (bound != null) {
        watchers.onSessionDetached(bound, conn);
      }
      conn.commands().shutdownNow();
      log.debug("ws closed connectionId={}", conn.connectionId());
    }
  }

  @OnError
  public void onError(Throwable exception) {
    log.warn("ws transport error: {}", exception.toString());
  }

  private CommandFrame tryParse(String payload) {
    try {
      return mapper.readValue(payload, CommandFrame.class);
    } catch (Exception e) {
      return null;
    }
  }

  private void writeFrame(WsConnectionState conn, ResponseFrame frame) {
    WebSocketConnection live =
        openConnections.findByConnectionId(conn.wsConnectionId()).orElse(null);
    if (live == null) {
      return;
    }
    try {
      String json = mapper.writeValueAsString(frame);
      WsOutbound.send(conn, live, sendTimeLimit(), List.of(() -> live.sendText(json)));
    } catch (Exception e) {
      log.warn("ws write failed connectionId={}: {}", conn.connectionId(), e.toString());
    }
  }

  private void writeBinaryPair(
      WsConnectionState conn, String commandId, DispatchResult.Binary bin) {
    byte[] bytes = bin.bytes();
    BinaryHeaderFrame header =
        BinaryHeaderFrame.of(commandId, bin.mime(), bytes.length, sha256Hex(bytes));
    String headerJson;
    try {
      headerJson = mapper.writeValueAsString(header);
    } catch (Exception e) {
      log.warn(
          "ws binary header serialize failed connectionId={}: {}",
          conn.connectionId(),
          e.toString());
      return;
    }
    WebSocketConnection live =
        openConnections.findByConnectionId(conn.wsConnectionId()).orElse(null);
    if (live == null) {
      return;
    }
    // Atomic pair: header text frame + binary frame must arrive adjacent on the wire,
    // never interleaved with watcher events or another command response.
    try {
      WsOutbound.send(
          conn,
          live,
          sendTimeLimit(),
          List.of(() -> live.sendText(headerJson), () -> live.sendBinary(Buffer.buffer(bytes))));
    } catch (Exception e) {
      log.warn("ws binary write failed connectionId={}: {}", conn.connectionId(), e.toString());
    }
  }

  private Duration sendTimeLimit() {
    return Duration.ofMillis(props.sendTimeLimitMs());
  }

  private static String sha256Hex(byte[] bytes) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
      StringBuilder sb = new StringBuilder(digest.length * 2);
      for (byte b : digest) {
        sb.append(Character.forDigit((b >> 4) & 0xF, 16));
        sb.append(Character.forDigit(b & 0xF, 16));
      }
      return sb.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }

  private void safeClose(CloseReason reason) {
    try {
      if (connection.isOpen()) {
        connection.closeAndAwait(reason);
      }
    } catch (Exception e) {
      log.debug("ws close failed: {}", e.toString());
    }
  }

  /** Close path that runs off the @OnOpen/@OnTextMessage callback thread. */
  private void safeCloseLive(WsConnectionState conn, CloseReason reason) {
    WebSocketConnection live =
        openConnections.findByConnectionId(conn.wsConnectionId()).orElse(null);
    if (live == null) {
      return;
    }
    try {
      live.closeAndAwait(reason);
    } catch (Exception e) {
      log.debug("ws close failed: {}", e.toString());
    }
  }
}
