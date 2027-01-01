package io.browserservice.api.error;

import java.util.Map;
import java.util.UUID;

/** The capture was dropped before it expired, to keep the cache under its byte limit. */
public class CaptureEvictedException extends ApiException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the error for one capture.
   *
   * @param captureId the evicted capture
   */
  public CaptureEvictedException(UUID captureId) {
    super(
        ErrorCode.CAPTURE_EVICTED,
        "capture evicted to free memory: " + captureId,
        Map.of("capture_id", captureId.toString()));
  }
}
