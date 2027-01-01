package io.browserservice.api.error;

import java.util.Map;

/**
 * Raised when a caller has used up its request budget. Maps to HTTP 429 with {@code Retry-After}.
 */
public class RateLimitExceededException extends ApiException {

  private static final long serialVersionUID = 1L;

  /** Creates the error with the number of seconds the caller should wait. */
  public RateLimitExceededException(long retryAfterSeconds) {
    super(
        ErrorCode.RATE_LIMITED,
        "request rate limit exceeded",
        Map.of(ErrorMapper.RETRY_AFTER_KEY, retryAfterSeconds));
  }
}
