package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;

public class UpstreamUnavailableException extends ApiException {
  public UpstreamUnavailableException(String message) {
    super("upstream_unavailable", Response.Status.BAD_GATEWAY, message);
  }

  public UpstreamUnavailableException(String message, Throwable cause) {
    super("upstream_unavailable", Response.Status.BAD_GATEWAY, message, null, cause);
  }
}
