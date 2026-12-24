package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class SessionCapExceededException extends ApiException {
  public SessionCapExceededException(int cap) {
    super(
        "session_cap_exceeded",
        Response.Status.TOO_MANY_REQUESTS,
        "concurrent session cap reached (" + cap + ")",
        Map.of("max_concurrent", cap));
  }
}
