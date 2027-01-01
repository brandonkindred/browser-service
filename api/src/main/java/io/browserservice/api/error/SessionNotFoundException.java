package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

public class SessionNotFoundException extends ApiException {
  public SessionNotFoundException(UUID id) {
    super(
        ErrorCode.SESSION_NOT_FOUND,
        "session not found: " + id,
        Map.of("session_id", id.toString()));
  }
}
