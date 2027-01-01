package io.browserservice.api.ws;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionEndedListener;
import io.browserservice.api.session.SessionLookup;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.ws.push.WatcherCoordinator;
import jakarta.inject.Singleton;
import java.util.UUID;

/**
 * Binds WebSocket connections to sessions, and unbinds them when their session ends, however it
 * ends.
 */
@Singleton
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "The collaborators are shared singletons")
public class SessionBindings implements SessionEndedListener {

  private final WsSessionConnections connections;
  private final WatcherCoordinator watchers;
  private final SessionStore store;

  /** Takes who is bound to what, who watches for them and which sessions are still open. */
  public SessionBindings(
      WsSessionConnections connections, WatcherCoordinator watchers, SessionStore store) {
    this.connections = connections;
    this.watchers = watchers;
    this.store = store;
  }

  /** Binds the connection and starts watching the session for it. */
  public void bind(WsConnectionState conn, UUID sessionId) {
    conn.bind(sessionId);
    watchers.onSessionAttached(sessionId, conn);
    // A session that ended since the caller confirmed it may have been announced before the
    // connection was there to be unbound. The record is removed before the event is published, so
    // either this sees it gone or the event sees the connection.
    SessionLookup now = store.lookup(sessionId);
    if (now instanceof SessionLookup.Expired expired) {
      expire(conn, sessionId, expired.reason());
    } else if (now instanceof SessionLookup.Missing) {
      release(conn, sessionId);
    }
  }

  /** Stops watching for the connection and unbinds it, unless it has moved to another session. */
  public void release(WsConnectionState conn, UUID sessionId) {
    watchers.onSessionDetached(sessionId, conn);
    conn.unbind(sessionId);
  }

  @Override
  public void onSessionEnded(SessionEnded event) {
    UUID id = event.id();
    for (WsConnectionState conn : connections.snapshot(id)) {
      switch (event.reason()) {
        case IDLE -> expire(conn, id, SessionRecord.ExpiryReason.IDLE);
        case ABSOLUTE -> expire(conn, id, SessionRecord.ExpiryReason.ABSOLUTE);
        default -> release(conn, id);
      }
    }
  }

  private void expire(WsConnectionState conn, UUID sessionId, SessionRecord.ExpiryReason reason) {
    watchers.onSessionDetached(sessionId, conn);
    conn.expire(sessionId, reason);
  }
}
