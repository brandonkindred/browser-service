package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

public class CaptureNotFoundException extends ApiException {
  public CaptureNotFoundException(UUID captureId) {
    super(
        ErrorCode.CAPTURE_NOT_FOUND,
        "capture not found: " + captureId,
        Map.of("capture_id", captureId.toString()));
  }
}
