package io.browserservice.api.error;

import java.util.Map;

public class AlreadyBoundException extends ApiException {
  public AlreadyBoundException(String boundSessionId) {
    super(
        ErrorCode.ALREADY_BOUND,
        "this connection is already bound to a session",
        Map.of("boundSessionId", boundSessionId));
  }
}
