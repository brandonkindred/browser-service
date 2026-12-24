package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import java.util.UUID;

public class CaptureExpiredException extends ApiException {
  public CaptureExpiredException(UUID captureId) {
    super(
        "capture_expired",
        Response.Status.GONE,
        "capture expired: " + captureId,
        Map.of("capture_id", captureId.toString()));
  }
}
