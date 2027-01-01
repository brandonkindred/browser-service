package io.browserservice.api.error;

public class DesktopSessionRequiredException extends ApiException {
  public DesktopSessionRequiredException() {
    super(ErrorCode.DESKTOP_SESSION_REQUIRED, "this operation is only valid for desktop sessions");
  }
}
