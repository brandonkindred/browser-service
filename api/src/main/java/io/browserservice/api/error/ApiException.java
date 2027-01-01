package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public abstract class ApiException extends RuntimeException {

  private final ErrorCode errorCode;
  private final Map<String, Object> details;

  protected ApiException(ErrorCode errorCode, String message) {
    this(errorCode, message, null, null);
  }

  protected ApiException(ErrorCode errorCode, String message, Map<String, Object> details) {
    this(errorCode, message, details, null);
  }

  protected ApiException(
      ErrorCode errorCode, String message, Map<String, Object> details, Throwable cause) {
    super(message, cause);
    this.errorCode = errorCode;
    this.details = details;
  }

  public ErrorCode getErrorCode() {
    return errorCode;
  }

  public String getCode() {
    return errorCode.getCode();
  }

  public Response.Status getHttpStatus() {
    return errorCode.getHttpStatus();
  }

  public Map<String, Object> getDetails() {
    return details;
  }
}
