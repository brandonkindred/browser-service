package io.browserservice.api.error;

public class UpstreamUnavailableException extends ApiException {
  public UpstreamUnavailableException(String message) {
    super(ErrorCode.UPSTREAM_UNAVAILABLE, message);
  }

  public UpstreamUnavailableException(String message, Throwable cause) {
    super(ErrorCode.UPSTREAM_UNAVAILABLE, message, null, cause);
  }
}
