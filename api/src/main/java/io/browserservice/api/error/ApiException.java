package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public abstract class ApiException extends RuntimeException {

  private final String code;
  private final Response.Status httpStatus;
  private final Map<String, Object> details;

  protected ApiException(String code, Response.Status httpStatus, String message) {
    this(code, httpStatus, message, null, null);
  }

  protected ApiException(
      String code, Response.Status httpStatus, String message, Map<String, Object> details) {
    this(code, httpStatus, message, details, null);
  }

  protected ApiException(
      String code,
      Response.Status httpStatus,
      String message,
      Map<String, Object> details,
      Throwable cause) {
    super(message, cause);
    this.code = code;
    this.httpStatus = httpStatus;
    this.details = details;
  }

  public String getCode() {
    return code;
  }

  public Response.Status getHttpStatus() {
    return httpStatus;
  }

  public Map<String, Object> getDetails() {
    return details;
  }
}
