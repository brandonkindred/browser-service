package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import java.util.UUID;

public class SessionBusyException extends ApiException {
  public SessionBusyException(UUID id) {
    super(
        "session_busy",
        Response.Status.CONFLICT,
        "session is busy serving another request: " + id,
        Map.of("session_id", id.toString()));
  }
}
