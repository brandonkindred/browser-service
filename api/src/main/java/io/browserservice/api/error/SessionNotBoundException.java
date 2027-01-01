package io.browserservice.api.error;

public class SessionNotBoundException extends ApiException {
  public SessionNotBoundException() {
    super(
        ErrorCode.SESSION_NOT_BOUND,
        "this connection is not bound to a session; send session.create or session.attach first");
  }
}
