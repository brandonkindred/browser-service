package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

/** The session is open, but another pod has its driver. Needs a shared session store to happen. */
public class SessionHeldElsewhereException extends ApiException {
  private static final long serialVersionUID = 1L;

  /** Creates the error for the session {@code id}. */
  public SessionHeldElsewhereException(UUID id) {
    super(
        ErrorCode.SESSION_HELD_ELSEWHERE,
        "session is held by another instance: " + id,
        Map.of("session_id", id.toString()));
  }
}
