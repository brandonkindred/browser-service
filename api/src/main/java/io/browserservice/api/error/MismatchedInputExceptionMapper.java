package io.browserservice.api.error;

import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

/**
 * Wins over the built-in Quarkus mapper for a body of the wrong JSON shape (an array where an
 * object belongs, say), so that REST answers with the same {@code validation_failed} envelope as
 * the WebSocket API.
 */
@Provider
@Priority(Priorities.USER - 100)
public class MismatchedInputExceptionMapper implements ExceptionMapper<MismatchedInputException> {

  @Override
  public Response toResponse(MismatchedInputException ex) {
    return new GlobalExceptionHandler().toResponse(ex);
  }
}
