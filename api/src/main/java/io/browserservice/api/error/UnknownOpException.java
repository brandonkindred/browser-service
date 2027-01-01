package io.browserservice.api.error;

import java.util.Map;

public class UnknownOpException extends ApiException {
  public UnknownOpException(String op) {
    super(ErrorCode.UNKNOWN_OP, "unknown op: " + op, Map.of("op", op == null ? "" : op));
  }
}
