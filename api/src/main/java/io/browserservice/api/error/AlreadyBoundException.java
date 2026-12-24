package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class AlreadyBoundException extends ApiException {
  public AlreadyBoundException(String boundSessionId) {
    super(
        "already_bound",
        Response.Status.CONFLICT,
        "this connection is already bound to a session",
        Map.of("boundSessionId", boundSessionId));
  }
}
