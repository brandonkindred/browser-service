package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

public class CaptureExpiredException extends ApiException {
  public CaptureExpiredException(UUID captureId) {
    super(
        ErrorCode.CAPTURE_EXPIRED,
        "capture expired: " + captureId,
        Map.of("capture_id", captureId.toString()));
  }
}
