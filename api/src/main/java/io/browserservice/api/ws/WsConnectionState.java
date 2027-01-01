package io.browserservice.api.ws;

import io.browserservice.api.error.SessionExpiredException;
import io.browserservice.api.error.SessionNotBoundException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionRecord;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Per-WebSocket-connection state held by the {@link SessionSocket} bean for the lifetime of one
 * Quarkus {@code @SessionScoped} WS connection. The connection's commands bind {@link
 * #boundSessionId}; whichever thread ends the session may unbind it.
 *
 * <p>Holds the Quarkus connection id ({@link #wsConnectionId}) rather than a reference to the
 * injected {@code WebSocketConnection} proxy: that proxy resolves through the
 * {@code @SessionScoped} CDI context, which is only active during endpoint callback methods.
 * Background threads (the per-connection command executor, the idle watchdog, the watcher
 * scheduler) look the live connection up via {@code OpenConnections.findByConnectionId(...)}
 * instead.
 */
public final class WsConnectionState {

  private final CallerId caller;
  private final String connectionId;
  private final String wsConnectionId;
  private final SerialExecutor commands;
  private final Semaphore queue;
  private final AtomicLong lastActivityNanos;

  /**
   * Guards the (binary-header, binary-frame) pair emitted for screenshot ops so it cannot be
   * interleaved on the wire with watcher events or with another connection-side write. All outbound
   * sends must be serialized through this lock.
   */
  private final ReentrantLock writeLock = new ReentrantLock();

  private volatile UUID boundSessionId;
  private Expiry expired;

  private record Expiry(UUID sessionId, SessionRecord.ExpiryReason reason) {}

  public WsConnectionState(
      CallerId caller,
      String connectionId,
      String wsConnectionId,
      SerialExecutor commands,
      Semaphore queue) {
    this.caller = caller;
    this.connectionId = connectionId;
    this.wsConnectionId = wsConnectionId;
    this.commands = commands;
    this.queue = queue;
    this.lastActivityNanos = new AtomicLong(System.nanoTime());
  }

  public CallerId caller() {
    return caller;
  }

  public String connectionId() {
    return connectionId;
  }

  /** Quarkus' WS connection id, used to look the live connection back up off the callback. */
  public String wsConnectionId() {
    return wsConnectionId;
  }

  public SerialExecutor commands() {
    return commands;
  }

  public Semaphore queue() {
    return queue;
  }

  public ReentrantLock writeLock() {
    return writeLock;
  }

  public UUID boundSessionId() {
    return boundSessionId;
  }

  public synchronized void bind(UUID sessionId) {
    this.boundSessionId = sessionId;
    this.expired = null;
  }

  /** Unbinds the connection only if it is still bound to {@code sessionId}. */
  public synchronized void unbind(UUID sessionId) {
    if (sessionId.equals(boundSessionId)) {
      this.boundSessionId = null;
    }
  }

  /**
   * As {@link #unbind}, and remembers until the next {@link #bind} that the session expired, so
   * that commands can say so.
   */
  public synchronized void expire(UUID sessionId, SessionRecord.ExpiryReason reason) {
    if (sessionId.equals(boundSessionId)) {
      this.boundSessionId = null;
      this.expired = new Expiry(sessionId, reason);
    }
  }

  /**
   * The session the connection is bound to.
   *
   * @throws SessionExpiredException if the one it was bound to expired
   * @throws SessionNotBoundException if it is bound to none
   */
  synchronized UUID requireSession() {
    if (boundSessionId != null) {
      return boundSessionId;
    }
    if (expired != null) {
      throw new SessionExpiredException(expired.sessionId(), expired.reason().wireValue());
    }
    throw new SessionNotBoundException();
  }

  public void touchActivity() {
    this.lastActivityNanos.set(System.nanoTime());
  }

  public long lastActivityNanos() {
    return lastActivityNanos.get();
  }
}
