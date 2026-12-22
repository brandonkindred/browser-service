package io.browserservice.api.ws;

import io.quarkus.websockets.next.CloseReason;
import io.quarkus.websockets.next.WebSocketConnection;
import io.smallrye.mutiny.TimeoutException;
import io.smallrye.mutiny.Uni;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one outbound write path for a WS connection. Both the wait for the connection's write lock
 * and each send are bounded: command threads and watcher threads are shared across connections, so
 * a client that stops reading must not be able to hold any of them indefinitely.
 */
public final class WsOutbound {

  private static final Logger log = LoggerFactory.getLogger(WsOutbound.class);

  private WsOutbound() {}

  /**
   * Writes {@code frames} adjacently on the wire. A peer that does not drain within {@code limit}
   * has its queued commands dropped and is closed. Other send failures propagate to the caller.
   */
  public static void send(
      WsConnectionState conn,
      WebSocketConnection live,
      Duration limit,
      List<Supplier<Uni<Void>>> frames) {
    try {
      if (!conn.writeLock().tryLock(limit.toNanos(), TimeUnit.NANOSECONDS)) {
        closeSlowConsumer(conn, live);
        return;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }
    try {
      for (Supplier<Uni<Void>> frame : frames) {
        frame.get().await().atMost(limit);
      }
    } catch (TimeoutException e) {
      closeSlowConsumer(conn, live);
    } finally {
      conn.writeLock().unlock();
    }
  }

  /** Closes without blocking on the close frame, which sits behind the stalled data. */
  private static void closeSlowConsumer(WsConnectionState conn, WebSocketConnection live) {
    log.warn("ws send timed out connectionId={}", conn.connectionId());
    conn.commands().shutdownNow();
    live.close(new CloseReason(SessionSocket.SEND_TIMEOUT_CODE, "send_timeout"))
        .subscribe()
        .with(ok -> {}, e -> log.debug("ws close failed: {}", e.toString()));
  }
}
