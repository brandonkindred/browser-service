package io.browserservice.api.error;

public class MobileSessionRequiredException extends ApiException {
  public MobileSessionRequiredException() {
    super(ErrorCode.MOBILE_SESSION_REQUIRED, "this operation is only valid for mobile sessions");
  }
}
