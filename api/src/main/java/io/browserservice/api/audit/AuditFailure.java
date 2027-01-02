package io.browserservice.api.audit;

import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.security.SsrfBlockedException;

/**
 * How a failed operation is audited. Every surface decides it here, so the same failure reads the
 * same wherever it happened.
 */
public record AuditFailure(AuditOutcome outcome, String reason) {

  /** The outcome and reason of an operation that threw {@code error}. */
  public static AuditFailure of(Exception error) {
    if (error instanceof SsrfBlockedException blocked) {
      return new AuditFailure(AuditOutcome.BLOCKED, blocked.reason().name());
    }
    // The class name only: messages can carry URLs or page content.
    return new AuditFailure(
        error instanceof SessionForbiddenException ? AuditOutcome.DENIED : AuditOutcome.FAILURE,
        error.getClass().getSimpleName());
  }
}
