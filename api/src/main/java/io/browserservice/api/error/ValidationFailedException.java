package io.browserservice.api.error;

import java.util.Map;

public class ValidationFailedException extends ApiException {
  public ValidationFailedException(String message) {
    super(ErrorCode.VALIDATION_FAILED, message);
  }

  public ValidationFailedException(String message, Map<String, Object> details) {
    super(ErrorCode.VALIDATION_FAILED, message, details);
  }

  public ValidationFailedException(String message, Throwable cause) {
    super(ErrorCode.VALIDATION_FAILED, message, null, cause);
  }
}
