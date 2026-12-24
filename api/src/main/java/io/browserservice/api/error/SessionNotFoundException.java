package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import java.util.UUID;

public class SessionNotFoundException extends ApiException {
  public SessionNotFoundException(UUID id) {
    super(
        "session_not_found",
        Response.Status.NOT_FOUND,
        "session not found: " + id,
        Map.of("session_id", id.toString()));
  }
}
