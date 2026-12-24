package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import java.util.UUID;

public class CaptureNotFoundException extends ApiException {
  public CaptureNotFoundException(UUID captureId) {
    super(
        "capture_not_found",
        Response.Status.NOT_FOUND,
        "capture not found: " + captureId,
        Map.of("capture_id", captureId.toString()));
  }
}
