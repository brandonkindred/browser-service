package io.browserservice.api.session;

import java.time.Instant;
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

  /** No pod has an open session with this id, and none is remembered as expired. */
  record Missing() implements SessionLookup {}

  /**
   * The session is gone because a time limit passed. Stores remember this for a limited time and
   * for a limited number of sessions, after which the id is {@link Missing}.
   *
   * @param owner whose session it was
   * @param reason which time limit passed
   * @param at when it was removed
   */
  record Expired(CallerId owner, SessionRecord.ExpiryReason reason, Instant at)
      implements SessionLookup {
    public Expired {
      Objects.requireNonNull(owner, "owner");
      Objects.requireNonNull(reason, "reason");
      Objects.requireNonNull(at, "at");
    }
  }
}
