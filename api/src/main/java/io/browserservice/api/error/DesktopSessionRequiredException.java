package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;

public class DesktopSessionRequiredException extends ApiException {
  public DesktopSessionRequiredException() {
    super(
        "desktop_session_required",
        Response.Status.CONFLICT,
        "this operation is only valid for desktop sessions");
  }
}
