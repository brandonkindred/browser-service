package io.browserservice.api.audit;

/** Kind of session lifecycle event in the audit trail. */
public enum AuditType {
  CREATE,
  NAVIGATE,
  CLOSE,
  DOM_ACTION,
  SCREENSHOT
}
