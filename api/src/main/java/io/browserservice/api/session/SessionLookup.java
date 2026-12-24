package io.browserservice.api.session;

import java.util.Objects;
import java.util.Optional;

/** What {@link SessionStore#lookup} knows about a session id. */
public sealed interface SessionLookup {

  /** The record, whichever pod holds the session. */
  default Optional<SessionRecord> found() {
    return Optional.empty();
  }

  /** This pod holds the session, so its driver is here. */
  record Held(SessionRecord session) implements SessionLookup {
    public Held {
      Objects.requireNonNull(session, "session");
    }

    @Override
    public Optional<SessionRecord> found() {
      return Optional.of(session);
    }
  }

  /** The session is open, but its driver is on the pod {@code podId}. */
  record HeldElsewhere(SessionRecord session, String podId) implements SessionLookup {
    public HeldElsewhere {
      Objects.requireNonNull(session, "session");
      Objects.requireNonNull(podId, "podId");
    }

    @Override
    public Optional<SessionRecord> found() {
      return Optional.of(session);
    }
  }

  /** No pod has an open session with this id. */
  record Missing() implements SessionLookup {}
}
