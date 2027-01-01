package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;

/**
 * Every error the API answers with: its wire code, its HTTP status, its meaning, and whether it may
 * carry a retry hint. {@code docs/errors.md} is generated from this list.
 */
public enum ErrorCode {
  SESSION_NOT_BOUND(
      "session_not_bound",
      Response.Status.BAD_REQUEST,
      "The WebSocket connection is not bound to a session."),
  SSRF_BLOCKED(
      "ssrf_blocked", Response.Status.BAD_REQUEST, "The navigation policy blocks the URL."),
  UNKNOWN_FRAME_TYPE(
      "unknown_frame_type",
      Response.Status.BAD_REQUEST,
      "The WebSocket frame has a type the server does not know."),
  UNKNOWN_OP(
      "unknown_op",
      Response.Status.BAD_REQUEST,
      "The WebSocket command names an operation the server does not know."),
  VALIDATION_FAILED(
      "validation_failed",
      Response.Status.BAD_REQUEST,
      "The request is malformed, or a field is missing or invalid."),
  INVALID_CLAIMS(
      "invalid_claims",
      Response.Status.UNAUTHORIZED,
      "The tenant or subject claim of the token is not usable."),
  MISSING_SUBJECT_CLAIM(
      "missing_subject_claim", Response.Status.UNAUTHORIZED, "The token has no `sub` claim."),
  MISSING_TENANT_CLAIM(
      "missing_tenant_claim", Response.Status.UNAUTHORIZED, "The token has no `tenant_id` claim."),
  UNAUTHENTICATED(
      "unauthenticated",
      Response.Status.UNAUTHORIZED,
      "There is no bearer token, or it is not valid."),
  FORBIDDEN("forbidden", Response.Status.FORBIDDEN, "The caller is not allowed to do this."),
  SESSION_FORBIDDEN(
      "session_forbidden", Response.Status.FORBIDDEN, "Another caller owns the session."),
  CAPTURE_NOT_FOUND(
      "capture_not_found", Response.Status.NOT_FOUND, "The caller has no capture with this id."),
  ELEMENT_HANDLE_NOT_FOUND(
      "element_handle_not_found",
      Response.Status.NOT_FOUND,
      "The session has no element with this handle."),
  ELEMENT_NOT_FOUND(
      "element_not_found", Response.Status.NOT_FOUND, "The page has no such element."),
  ROUTE_NOT_FOUND("route_not_found", Response.Status.NOT_FOUND, "No operation has this path."),
  SESSION_NOT_FOUND(
      "session_not_found", Response.Status.NOT_FOUND, "There is no open session with this id."),
  METHOD_NOT_ALLOWED(
      "method_not_allowed",
      Response.Status.METHOD_NOT_ALLOWED,
      "The path does not accept this HTTP method."),
  NOT_ACCEPTABLE(
      "not_acceptable",
      Response.Status.NOT_ACCEPTABLE,
      "The operation cannot answer in the requested media type."),
  UPSTREAM_TIMEOUT("upstream_timeout", Response.Status.REQUEST_TIMEOUT, "The browser timed out."),
  ALREADY_BOUND(
      "already_bound",
      Response.Status.CONFLICT,
      "The WebSocket connection is already bound to a session."),
  DESKTOP_SESSION_REQUIRED(
      "desktop_session_required",
      Response.Status.CONFLICT,
      "The operation needs a desktop session."),
  MOBILE_SESSION_REQUIRED(
      "mobile_session_required", Response.Status.CONFLICT, "The operation needs a mobile session."),
  SESSION_BUSY(
      "session_busy", Response.Status.CONFLICT, "Another command is still running on the session."),
  SESSION_HELD_ELSEWHERE(
      "session_held_elsewhere",
      Response.Status.CONFLICT,
      "Another instance of the service holds the session."),
  STALE_ELEMENT(
      "stale_element", Response.Status.CONFLICT, "The element is no longer part of the page."),
  UNHANDLED_ALERT(
      "unhandled_alert", Response.Status.CONFLICT, "An open browser alert blocks the command."),
  CAPTURE_EVICTED(
      "capture_evicted", Response.Status.GONE, "The capture was dropped to free memory."),
  CAPTURE_EXPIRED("capture_expired", Response.Status.GONE, "The capture is too old to fetch."),
  SESSION_EXPIRED(
      "session_expired",
      Response.Status.GONE,
      "A time limit ended the session. Only its owner is told."),
  SCREENSHOT_TOO_LARGE(
      "screenshot_too_large",
      Response.Status.REQUEST_ENTITY_TOO_LARGE,
      "The screenshot does not fit in a WebSocket frame."),
  UNSUPPORTED_MEDIA_TYPE(
      "unsupported_media_type",
      Response.Status.UNSUPPORTED_MEDIA_TYPE,
      "The operation cannot read the request media type."),
  RATE_LIMITED(
      "rate_limited",
      Response.Status.TOO_MANY_REQUESTS,
      "The caller has used up its request budget.",
      true),
  SESSION_CAP_EXCEEDED(
      "session_cap_exceeded",
      Response.Status.TOO_MANY_REQUESTS,
      "The limit on open sessions is reached."),
  INTERNAL_ERROR(
      "internal_error",
      Response.Status.INTERNAL_SERVER_ERROR,
      "An unexpected error. The message gives no detail."),
  SCREENSHOT_ENCODING_FAILED(
      "screenshot_encoding_failed",
      Response.Status.INTERNAL_SERVER_ERROR,
      "The service could not encode the screenshot."),
  UPSTREAM_UNAVAILABLE(
      "upstream_unavailable",
      Response.Status.BAD_GATEWAY,
      "The Selenium grid or the browser cannot be reached."),
  WEBDRIVER_ERROR(
      "webdriver_error", Response.Status.BAD_GATEWAY, "The browser failed the command."),
  COMMAND_QUEUE_FULL(
      "command_queue_full",
      Response.Status.SERVICE_UNAVAILABLE,
      "The WebSocket connection has too many commands waiting."),
  CONCURRENCY_EXCEEDED(
      "concurrency_exceeded",
      Response.Status.SERVICE_UNAVAILABLE,
      "Too many browser operations are running at once."),
  GRID_EXHAUSTED(
      "grid_exhausted",
      Response.Status.SERVICE_UNAVAILABLE,
      "No Selenium replica has room for a new browser."),
  SELENIUM_CIRCUIT_OPEN(
      "selenium_circuit_open",
      Response.Status.SERVICE_UNAVAILABLE,
      "Selenium is failing, so calls to it are paused.",
      true),
  SELENIUM_CALL_TIMEOUT(
      "selenium_call_timeout",
      Response.Status.GATEWAY_TIMEOUT,
      "A browser call ran past the service time limit.");

  private final String code;
  private final Response.Status httpStatus;
  private final String meaning;
  private final boolean retryHint;

  ErrorCode(String code, Response.Status httpStatus, String meaning) {
    this(code, httpStatus, meaning, false);
  }

  ErrorCode(String code, Response.Status httpStatus, String meaning, boolean retryHint) {
    this.code = code;
    this.httpStatus = httpStatus;
    this.meaning = meaning;
    this.retryHint = retryHint;
  }

  /** The value clients see in {@code error.code}. */
  public String getCode() {
    return code;
  }

  /** The status of a response carrying this code. */
  public Response.Status getHttpStatus() {
    return httpStatus;
  }

  /** What happened, in a sentence for the error reference. */
  public String getMeaning() {
    return meaning;
  }

  /** Whether a response carrying this code may send {@code Retry-After}. */
  public boolean hasRetryHint() {
    return retryHint;
  }
}
