package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;

public class MobileSessionRequiredException extends ApiException {
  public MobileSessionRequiredException() {
    super(
        "mobile_session_required",
        Response.Status.CONFLICT,
        "this operation is only valid for mobile sessions");
  }
}
