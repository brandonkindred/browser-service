package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

public class SessionForbiddenException extends ApiException {

  private final UUID id;

  public SessionForbiddenException(UUID sessionId) {
    super(
        ErrorCode.SESSION_FORBIDDEN,
        "session is owned by a different caller: " + sessionId,
        Map.of("session_id", sessionId.toString()));
    this.id = sessionId;
  }

  public UUID sessionId() {
    return id;
  }
}
