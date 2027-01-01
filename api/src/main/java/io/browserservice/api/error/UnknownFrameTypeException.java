package io.browserservice.api.error;

import java.util.Map;

public class UnknownFrameTypeException extends ApiException {
  public UnknownFrameTypeException(String type) {
    super(
        ErrorCode.UNKNOWN_FRAME_TYPE,
        "unknown frame type: " + type,
        Map.of("type", type == null ? "" : type));
  }
}
