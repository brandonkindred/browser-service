package io.browserservice.api.error;

import java.util.Map;

public class ScreenshotTooLargeException extends ApiException {

  public ScreenshotTooLargeException(long size, long limit) {
    super(
        ErrorCode.SCREENSHOT_TOO_LARGE,
        "screenshot exceeds maxBinaryFrameBytes",
        Map.of("size", size, "limit", limit));
  }
}
