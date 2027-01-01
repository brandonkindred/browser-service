package io.browserservice.api.session;

/**
 * Reacts to the end of a session. Every bean of this type is called, on the thread that ended the
 * session, so it should not block for long. What one throws is logged and affects nothing else.
 */
@FunctionalInterface
public interface SessionEndedListener {

  /** Called once for each ended session. */
  void onSessionEnded(SessionEnded event);
}
