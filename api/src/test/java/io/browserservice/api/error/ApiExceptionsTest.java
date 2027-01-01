package io.browserservice.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApiExceptionsTest {

  @Test
  void sessionNotFoundCarriesId() {
    UUID id = UUID.randomUUID();
    SessionNotFoundException ex = new SessionNotFoundException(id);

    assertThat(ex.getCode()).isEqualTo("session_not_found");
    assertThat(statusCode(ex.getHttpStatus())).isEqualTo(404);
    assertThat(ex.getDetails()).containsEntry("session_id", id.toString());
    assertThat(ex.getMessage()).contains(id.toString());
  }

  @Test
  void sessionCapExceededReportsMax() {
    SessionCapExceededException ex = new SessionCapExceededException(20);
    assertThat(ex.getCode()).isEqualTo("session_cap_exceeded");
    assertThat(statusCode(ex.getHttpStatus())).isEqualTo(429);
    assertThat(ex.getDetails()).containsEntry("max_concurrent", 20);
  }

  @Test
  void sessionBusyCarriesId() {
    UUID id = UUID.randomUUID();
    SessionBusyException ex = new SessionBusyException(id);
    assertThat(ex.getCode()).isEqualTo("session_busy");
    assertThat(statusCode(ex.getHttpStatus())).isEqualTo(409);
    assertThat(ex.getDetails()).containsEntry("session_id", id.toString());
  }

  @Test
  void elementHandleNotFoundCarriesHandle() {
    ElementHandleNotFoundException ex = new ElementHandleNotFoundException("el_42");
    assertThat(ex.getCode()).isEqualTo("element_handle_not_found");
    assertThat(statusCode(ex.getHttpStatus())).isEqualTo(404);
    assertThat(ex.getDetails()).containsEntry("element_handle", "el_42");
  }

  @Test
  void captureNotFoundAndExpiredMapCorrectly() {
    UUID id = UUID.randomUUID();
    CaptureNotFoundException nf = new CaptureNotFoundException(id);
    CaptureExpiredException expired = new CaptureExpiredException(id);

    assertThat(nf.getCode()).isEqualTo("capture_not_found");
    assertThat(statusCode(nf.getHttpStatus())).isEqualTo(404);
    assertThat(expired.getCode()).isEqualTo("capture_expired");
    assertThat(statusCode(expired.getHttpStatus())).isEqualTo(410);
  }

  @Test
  void mobileVsDesktopRequiredMapToConflict() {
    assertThat(new MobileSessionRequiredException().getCode()).isEqualTo("mobile_session_required");
    assertThat(statusCode(new MobileSessionRequiredException().getHttpStatus())).isEqualTo(409);
    assertThat(new DesktopSessionRequiredException().getCode())
        .isEqualTo("desktop_session_required");
    assertThat(statusCode(new DesktopSessionRequiredException().getHttpStatus())).isEqualTo(409);
  }

  @Test
  void upstreamUnavailableSupportsCause() {
    Throwable cause = new RuntimeException("boom");
    UpstreamUnavailableException withCause = new UpstreamUnavailableException("bad", cause);
    UpstreamUnavailableException bare = new UpstreamUnavailableException("bad");

    assertThat(withCause.getCode()).isEqualTo("upstream_unavailable");
    assertThat(statusCode(withCause.getHttpStatus())).isEqualTo(502);
    assertThat(withCause.getCause()).isSameAs(cause);
    assertThat(bare.getCode()).isEqualTo("upstream_unavailable");
    assertThat(statusCode(bare.getHttpStatus())).isEqualTo(502);
    assertThat(bare.getCause()).isNull();
  }

  @Test
  void validationFailedHasDetailsOverload() {
    ValidationFailedException msgOnly = new ValidationFailedException("bad");
    ValidationFailedException withDetails =
        new ValidationFailedException("bad", java.util.Map.of("field", "x"));

    assertThat(msgOnly.getCode()).isEqualTo("validation_failed");
    assertThat(statusCode(msgOnly.getHttpStatus())).isEqualTo(400);
    assertThat(msgOnly.getDetails()).isNull();
    assertThat(withDetails.getCode()).isEqualTo("validation_failed");
    assertThat(withDetails.getDetails()).containsEntry("field", "x");
    assertThat(statusCode(withDetails.getHttpStatus())).isEqualTo(400);
  }

  @Test
  void callerUnidentifiedMapsToUnauthorized() {
    CallerUnidentifiedException bare = new CallerUnidentifiedException();
    CallerUnidentifiedException withReason = new CallerUnidentifiedException("blank");
    CallerUnidentifiedException withCode =
        new CallerUnidentifiedException(ErrorCode.MISSING_TENANT_CLAIM, "no tenant");
    Throwable cause = new IllegalArgumentException("blank");
    CallerUnidentifiedException withCause =
        new CallerUnidentifiedException(ErrorCode.MISSING_SUBJECT_CLAIM, "no subject", cause);

    assertThat(bare.getCode()).isEqualTo("unauthenticated");
    assertThat(statusCode(bare.getHttpStatus())).isEqualTo(401);
    assertThat(bare.getCause()).isNull();
    assertThat(withReason.getCode()).isEqualTo("unauthenticated");
    assertThat(statusCode(withReason.getHttpStatus())).isEqualTo(401);
    assertThat(withReason.getMessage()).isEqualTo("blank");
    assertThat(withCode.getCode()).isEqualTo("missing_tenant_claim");
    assertThat(statusCode(withCode.getHttpStatus())).isEqualTo(401);
    assertThat(withCause.getCode()).isEqualTo("missing_subject_claim");
    assertThat(statusCode(withCause.getHttpStatus())).isEqualTo(401);
    assertThat(withCause.getCause()).isSameAs(cause);
  }

  @Test
  void websocketProtocolExceptionsCarryCodeStatusAndDetails() {
    assertException(new AlreadyBoundException("s-1"), "already_bound", 409);
    assertThat(new AlreadyBoundException("s-1").getDetails())
        .containsEntry("boundSessionId", "s-1");
    assertException(new CommandQueueFullException(8), "command_queue_full", 503);
    assertThat(new CommandQueueFullException(8).getDetails()).containsEntry("queueDepth", 8);
    assertException(new SessionNotBoundException(), "session_not_bound", 400);
    assertException(new UnknownFrameTypeException("x"), "unknown_frame_type", 400);
    assertThat(new UnknownFrameTypeException("x").getDetails()).containsEntry("type", "x");
    assertThat(new UnknownFrameTypeException(null).getDetails()).containsEntry("type", "");
    assertException(new UnknownOpException("x"), "unknown_op", 400);
    assertThat(new UnknownOpException("x").getDetails()).containsEntry("op", "x");
    assertThat(new UnknownOpException(null).getDetails()).containsEntry("op", "");
  }

  @Test
  void rateLimitAndScreenshotExceptionsCarryCodeStatusAndDetails() {
    assertException(new RateLimitExceededException(60), "rate_limited", 429);
    assertThat(new RateLimitExceededException(60).getDetails())
        .containsEntry("retry_after_seconds", 60L);
    assertException(new ScreenshotTooLargeException(11, 10), "screenshot_too_large", 413);
    assertThat(new ScreenshotTooLargeException(11, 10).getDetails())
        .containsEntry("size", 11L)
        .containsEntry("limit", 10L);
    assertException(
        new ScreenshotEncodingFailedException("bad"), "screenshot_encoding_failed", 500);
    assertException(
        new ScreenshotEncodingFailedException("bad", new RuntimeException()),
        "screenshot_encoding_failed",
        500);
  }

  @Test
  void sessionForbiddenCarriesId() {
    UUID id = UUID.randomUUID();
    SessionForbiddenException ex = new SessionForbiddenException(id);

    assertThat(ex.getCode()).isEqualTo("session_forbidden");
    assertThat(statusCode(ex.getHttpStatus())).isEqualTo(403);
    assertThat(ex.getDetails()).containsEntry("session_id", id.toString());
    assertThat(ex.getMessage()).contains(id.toString());
  }

  @Test
  void errorMapperRoutesNewExceptionsByCodeAndStatus() {
    UUID id = UUID.randomUUID();

    ErrorMapper.Mapped unidentified = ErrorMapper.map(new CallerUnidentifiedException(), "req-1");
    assertThat(statusCode(unidentified.status())).isEqualTo(401);
    assertThat(unidentified.body().code()).isEqualTo("unauthenticated");
    assertThat(unidentified.body().requestId()).isEqualTo("req-1");

    ErrorMapper.Mapped forbidden = ErrorMapper.map(new SessionForbiddenException(id), "req-2");
    assertThat(statusCode(forbidden.status())).isEqualTo(403);
    assertThat(forbidden.body().code()).isEqualTo("session_forbidden");
    assertThat(forbidden.body().details()).containsEntry("session_id", id.toString());
  }

  private static void assertException(ApiException ex, String code, int status) {
    assertThat(ex.getCode()).isEqualTo(code);
    assertThat(statusCode(ex.getHttpStatus())).isEqualTo(status);
  }

  /** Reads the numeric status without naming its type: int or JAX-RS status. */
  private static int statusCode(Object status) {
    if (status instanceof Number number) {
      return number.intValue();
    }
    for (String accessor : new String[] {"getStatusCode", "value"}) {
      try {
        return (int) status.getClass().getMethod(accessor).invoke(status);
      } catch (NoSuchMethodException ignored) {
        // try the next accessor
      } catch (ReflectiveOperationException e) {
        throw new AssertionError(e);
      }
    }
    throw new AssertionError("no numeric status on " + status.getClass());
  }
}
