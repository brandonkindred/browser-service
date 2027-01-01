package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;

/** The wire code of each error, with the HTTP status it is answered with. */
public enum ErrorCode {
  SESSION_NOT_BOUND("session_not_bound", Response.Status.BAD_REQUEST),
  SSRF_BLOCKED("ssrf_blocked", Response.Status.BAD_REQUEST),
  UNKNOWN_FRAME_TYPE("unknown_frame_type", Response.Status.BAD_REQUEST),
  UNKNOWN_OP("unknown_op", Response.Status.BAD_REQUEST),
  VALIDATION_FAILED("validation_failed", Response.Status.BAD_REQUEST),
  INVALID_CLAIMS("invalid_claims", Response.Status.UNAUTHORIZED),
  MISSING_SUBJECT_CLAIM("missing_subject_claim", Response.Status.UNAUTHORIZED),
  MISSING_TENANT_CLAIM("missing_tenant_claim", Response.Status.UNAUTHORIZED),
  UNAUTHENTICATED("unauthenticated", Response.Status.UNAUTHORIZED),
  SESSION_FORBIDDEN("session_forbidden", Response.Status.FORBIDDEN),
  CAPTURE_NOT_FOUND("capture_not_found", Response.Status.NOT_FOUND),
  ELEMENT_HANDLE_NOT_FOUND("element_handle_not_found", Response.Status.NOT_FOUND),
  SESSION_NOT_FOUND("session_not_found", Response.Status.NOT_FOUND),
  ALREADY_BOUND("already_bound", Response.Status.CONFLICT),
  DESKTOP_SESSION_REQUIRED("desktop_session_required", Response.Status.CONFLICT),
  MOBILE_SESSION_REQUIRED("mobile_session_required", Response.Status.CONFLICT),
  SESSION_BUSY("session_busy", Response.Status.CONFLICT),
  SESSION_HELD_ELSEWHERE("session_held_elsewhere", Response.Status.CONFLICT),
  CAPTURE_EVICTED("capture_evicted", Response.Status.GONE),
  CAPTURE_EXPIRED("capture_expired", Response.Status.GONE),
  SCREENSHOT_TOO_LARGE("screenshot_too_large", Response.Status.REQUEST_ENTITY_TOO_LARGE),
  RATE_LIMITED("rate_limited", Response.Status.TOO_MANY_REQUESTS),
  SESSION_CAP_EXCEEDED("session_cap_exceeded", Response.Status.TOO_MANY_REQUESTS),
  SCREENSHOT_ENCODING_FAILED("screenshot_encoding_failed", Response.Status.INTERNAL_SERVER_ERROR),
  UPSTREAM_UNAVAILABLE("upstream_unavailable", Response.Status.BAD_GATEWAY),
  COMMAND_QUEUE_FULL("command_queue_full", Response.Status.SERVICE_UNAVAILABLE),
  GRID_EXHAUSTED("grid_exhausted", Response.Status.SERVICE_UNAVAILABLE);

  private final String code;
  private final Response.Status httpStatus;

  ErrorCode(String code, Response.Status httpStatus) {
    this.code = code;
    this.httpStatus = httpStatus;
  }

  /** The value clients see in {@code error.code}. */
  public String getCode() {
    return code;
  }

  /** The status of a response carrying this code. */
  public Response.Status getHttpStatus() {
    return httpStatus;
  }
}
