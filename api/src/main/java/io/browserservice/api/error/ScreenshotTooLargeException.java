package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class ScreenshotTooLargeException extends ApiException {

  public ScreenshotTooLargeException(long size, long limit) {
    super(
        "screenshot_too_large",
        Response.Status.REQUEST_ENTITY_TOO_LARGE,
        "screenshot exceeds maxBinaryFrameBytes",
        Map.of("size", size, "limit", limit));
  }
}
