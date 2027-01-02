package io.browserservice.api.session;

/**
 * What {@link SessionRegistry} holds: something on this pod that a session keeps open, and how to
 * close it. The metadata of a session is not here but in {@link SessionStore}.
 *
 * <p>Each session holds one permit of the registry it is registered in, which {@link
 * SessionRegistry#remove(String)} gives back when its {@link #closeOnce()} returns {@code true}.
 */
public interface ManagedSession {

  /** The identifier the registry files this session under, unique across all kinds of session. */
  String key();

  /** Whether a command is running, which holds off idle expiry. */
  default boolean isCommandRunning() {
    return false;
  }

  /** Whether the session has been closed. */
  boolean isClosed();

  /**
   * Closes the session and frees what it holds. Returns {@code true} for the one call that closed
   * it, and {@code false} after that. Must not throw.
   */
  boolean closeOnce();
}
