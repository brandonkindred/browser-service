package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

/** The caller's session is gone because a time limit passed. Only its owner is told. */
public class SessionExpiredException extends ApiException {
  private static final long serialVersionUID = 1L;

  /** Names the session and the limit that ended it. */
  public SessionExpiredException(UUID id, String reason) {
    super(
        ErrorCode.SESSION_EXPIRED,
        "session expired: " + id,
        Map.of("session_id", id.toString(), "reason", reason));
  }
}
