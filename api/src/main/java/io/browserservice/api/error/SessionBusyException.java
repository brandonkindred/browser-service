package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

public class SessionBusyException extends ApiException {
  public SessionBusyException(UUID id) {
    super(
        ErrorCode.SESSION_BUSY,
        "session is busy serving another request: " + id,
        Map.of("session_id", id.toString()));
  }
}
