package io.browserservice.api.gateway;

import io.browserservice.api.dto.ErrorDetail;
import io.browserservice.api.error.SessionForbiddenException;

/**
 * One command, as a surface hands it to the {@link CommandGateway}: how to read it, run it and
 * answer it. An implementation does the surface's I/O and holds no policy.
 *
 * @param <R> what the command returns
 */
public interface Exchange<R> {

  /** Parses the command. What it rejects does not count against the caller's limit. */
  void read() throws Exception;

  /** Runs the command that {@link #read} parsed. */
  R execute() throws Exception;

  /** Sends the result. */
  void answer(R result);

  /** Sends why the command failed. */
  void fail(ErrorDetail error);

  /** Reacts to the caller using a session that is not theirs. */
  void forbid(SessionForbiddenException refusal);
}
