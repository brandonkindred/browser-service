package io.browserservice.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
import org.junit.jupiter.api.Test;

class ErrorMapperFaultToleranceTest {

  @Test
  void circuitBreakerOpenMapsTo503WithRetryAfterDetail() {
    ErrorMapper.Mapped mapped =
        ErrorMapper.map(new CircuitBreakerOpenException("selenium open"), "req-1");

    assertThat(mapped.status()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE);
    assertThat(mapped.body().code()).isEqualTo("selenium_circuit_open");
    assertThat(mapped.body().details()).containsEntry(ErrorMapper.RETRY_AFTER_KEY, 30);
    assertThat(mapped.body().requestId()).isEqualTo("req-1");
  }

  @Test
  void bulkheadMapsTo503WithoutRetryAfter() {
    // No Retry-After: holders are bounded only by per-method @Timeout (some methods have none),
    // so any specific hint would lie to clients. Backoff is the caller's responsibility.
    ErrorMapper.Mapped mapped = ErrorMapper.map(new BulkheadException("at-capacity"), "req-2");

    assertThat(mapped.status()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE);
    assertThat(mapped.body().code()).isEqualTo("concurrency_exceeded");
    assertThat(mapped.body().details()).isNull();
  }

  @Test
  void faultToleranceTimeoutMapsTo504WithDistinctCode() {
    // Distinct code from the Selenium TimeoutException → 408 upstream_timeout case so callers
    // parsing the error code can tell them apart.
    ErrorMapper.Mapped mapped = ErrorMapper.map(new TimeoutException("slow upstream"), "req-3");

    assertThat(mapped.status()).isEqualTo(Response.Status.GATEWAY_TIMEOUT);
    assertThat(mapped.body().code()).isEqualTo("selenium_call_timeout");
    assertThat(mapped.body().details()).isNull();
  }

  @Test
  void screenshotEncodingFailedMapsTo500WithLocalErrorCode() {
    // Local PNG encoding failure must not be labeled as upstream_unavailable / 502 — the failure
    // is in our own pipeline, not Selenium's.
    ErrorMapper.Mapped mapped =
        ErrorMapper.map(
            new ScreenshotEncodingFailedException("encode failed", new java.io.IOException("disk")),
            "req-4");

    assertThat(mapped.status()).isEqualTo(Response.Status.INTERNAL_SERVER_ERROR);
    assertThat(mapped.body().code()).isEqualTo("screenshot_encoding_failed");
  }
}
