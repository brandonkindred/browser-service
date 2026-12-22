package io.browserservice.api.error;

import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * Raised when a caller has used up its request budget. Maps to HTTP 429 with {@code Retry-After}.
 */
public class RateLimitExceededException extends ApiException {

  private static final long serialVersionUID = 1L;

  static final String CODE = "rate_limited";

  /** Creates the error with the number of seconds the caller should wait. */
  public RateLimitExceededException(long retryAfterSeconds) {
    super(
        CODE,
        HttpStatus.TOO_MANY_REQUESTS,
        "request rate limit exceeded",
        Map.of(ErrorMapper.RETRY_AFTER_KEY, retryAfterSeconds));
  }
}
