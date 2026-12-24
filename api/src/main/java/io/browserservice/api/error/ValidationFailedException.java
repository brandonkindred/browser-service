package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class ValidationFailedException extends ApiException {
  public ValidationFailedException(String message) {
    super("validation_failed", Response.Status.BAD_REQUEST, message);
  }

  public ValidationFailedException(String message, Map<String, Object> details) {
    super("validation_failed", Response.Status.BAD_REQUEST, message, details);
  }

  public ValidationFailedException(String message, Throwable cause) {
    super("validation_failed", Response.Status.BAD_REQUEST, message, null, cause);
  }
}
