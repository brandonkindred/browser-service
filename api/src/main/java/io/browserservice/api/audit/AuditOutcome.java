package io.browserservice.api.audit;

/** How an audited operation ended. */
public enum AuditOutcome {
  SUCCESS,
  FAILURE,
  /** Stopped by the SSRF guard. */
  BLOCKED,
  /** The caller does not own the session. */
  DENIED
}
