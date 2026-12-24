package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;

public class SessionNotBoundException extends ApiException {
  public SessionNotBoundException() {
    super(
        "session_not_bound",
        Response.Status.BAD_REQUEST,
        "this connection is not bound to a session; send session.create or session.attach first");
  }
}
