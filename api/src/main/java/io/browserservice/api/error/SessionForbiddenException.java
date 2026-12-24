package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import java.util.UUID;

public class SessionForbiddenException extends ApiException {

  private final UUID id;

  public SessionForbiddenException(UUID sessionId) {
    super(
        "session_forbidden",
        Response.Status.FORBIDDEN,
        "session is owned by a different caller: " + sessionId,
        Map.of("session_id", sessionId.toString()));
    this.id = sessionId;
  }

  public UUID sessionId() {
    return id;
  }
}
