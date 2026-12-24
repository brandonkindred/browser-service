package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class UnknownFrameTypeException extends ApiException {
  public UnknownFrameTypeException(String type) {
    super(
        "unknown_frame_type",
        Response.Status.BAD_REQUEST,
        "unknown frame type: " + type,
        Map.of("type", type == null ? "" : type));
  }
}
