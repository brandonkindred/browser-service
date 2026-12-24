package io.browserservice.api.ws;

import io.browserservice.api.error.AlreadyBoundException;
import io.browserservice.api.error.SessionNotBoundException;
import io.browserservice.api.session.CallerId;
import java.util.UUID;

/**
 * The single definition of one WebSocket operation.
 *
 * @param name the {@code op} a command frame carries
 * @param requestType the type of the command's {@code params}; {@link NoParams} if it takes none
 * @param binding what the connection must be bound to for the command to run
 * @param paramsFirst whether invalid params are reported before a missing session
 * @param handler runs the command with an already validated request
 */
public record CommandDescriptor<R>(
    String name, Class<R> requestType, Binding binding, boolean paramsFirst, Handler<R> handler) {

  /** Whether the connection must, must not, or need not be bound to a session. */
  public enum Binding {
    BOUND,
    UNBOUND,
    ANY
  }

  /** Request type of operations that take no params. */
  public record NoParams() {}

  /**
   * Runs a command. The result is the JSON response value, a {@link DispatchResult}, or {@code
   * null} for an empty response.
   */
  @FunctionalInterface
  public interface Handler<R> {
    /** Runs the command for the connection that sent it. */
    Object handle(WsConnectionState conn, R request);
  }

  /** Handler of an operation on the session the connection is bound to. */
  @FunctionalInterface
  interface BoundHandler<R> {
    Object handle(WsConnectionState conn, UUID sessionId, CallerId caller, R request);
  }

  static <R> CommandDescriptor<R> bound(String name, Class<R> type, BoundHandler<R> handler) {
    return onSession(name, type, false, handler);
  }

  /** A bound operation that reports invalid params even on an unbound connection. */
  static <R> CommandDescriptor<R> boundReadingParamsFirst(
      String name, Class<R> type, BoundHandler<R> handler) {
    return onSession(name, type, true, handler);
  }

  private static <R> CommandDescriptor<R> onSession(
      String name, Class<R> type, boolean paramsFirst, BoundHandler<R> handler) {
    return new CommandDescriptor<>(
        name,
        type,
        Binding.BOUND,
        paramsFirst,
        (conn, request) -> handler.handle(conn, requireBound(conn), conn.caller(), request));
  }

  /**
   * An operation that binds the connection. An already bound connection is refused before the
   * params are read.
   */
  static <R> CommandDescriptor<R> binding(String name, Class<R> type, Handler<R> handler) {
    return new CommandDescriptor<>(
        name,
        type,
        Binding.UNBOUND,
        false,
        (conn, request) -> {
          requireUnbound(conn);
          return handler.handle(conn, request);
        });
  }

  /** An operation that neither needs nor changes the connection's session. */
  static <R> CommandDescriptor<R> unbound(String name, Class<R> type, Handler<R> handler) {
    return new CommandDescriptor<>(name, type, Binding.ANY, false, handler);
  }

  /** Whether the connection must be bound to a session. */
  public boolean needsSession() {
    return binding == Binding.BOUND;
  }

  /** Throws if the connection's binding does not allow this command. */
  void checkBinding(WsConnectionState conn) {
    switch (binding) {
      case BOUND -> requireBound(conn);
      case UNBOUND -> requireUnbound(conn);
      default -> {}
    }
  }

  static UUID requireBound(WsConnectionState conn) {
    UUID id = conn.boundSessionId();
    if (id == null) {
      throw new SessionNotBoundException();
    }
    return id;
  }

  private static void requireUnbound(WsConnectionState conn) {
    UUID id = conn.boundSessionId();
    if (id != null) {
      throw new AlreadyBoundException(id.toString());
    }
  }
}
