package io.browserservice.api.error;

import java.util.Map;

public class SessionCapExceededException extends ApiException {
  public SessionCapExceededException(int cap) {
    super(
        ErrorCode.SESSION_CAP_EXCEEDED,
        "concurrent session cap reached (" + cap + ")",
        Map.of("max_concurrent", cap));
  }
}
