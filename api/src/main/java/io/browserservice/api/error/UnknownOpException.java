package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class UnknownOpException extends ApiException {
  public UnknownOpException(String op) {
    super(
        "unknown_op",
        Response.Status.BAD_REQUEST,
        "unknown op: " + op,
        Map.of("op", op == null ? "" : op));
  }
}
