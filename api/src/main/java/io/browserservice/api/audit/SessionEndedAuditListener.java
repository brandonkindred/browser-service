package io.browserservice.api.audit;

import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionEndedListener;
import io.browserservice.api.session.SessionKind;
import jakarta.inject.Singleton;
import java.util.Locale;

/** Records the CLOSE of every session that ends, on either surface. */
@Singleton
public class SessionEndedAuditListener implements SessionEndedListener {

  private final SessionAudit audit;

  /** Takes the writer of the events. */
  public SessionEndedAuditListener(SessionAudit audit) {
    this.audit = audit;
  }

  @Override
  public void onSessionEnded(SessionEnded event) {
    SessionEnded.Details session = event.session();
    // An orphan's record has gone, and with it the owner an event would name.
    if (session == null) {
      return;
    }
    String action;
    String reason = event.detail();
    if (event.kind() == SessionKind.WD_HUB) {
      boolean expired =
          event.reason() == SessionEnded.Reason.IDLE
              || event.reason() == SessionEnded.Reason.ABSOLUTE;
      action = expired ? "wd.session.expire" : "wd.session.close";
      if (expired) {
        reason = event.reason().name().toLowerCase(Locale.ROOT);
      }
    } else {
      // A close that comes after a deadline passed counts as an expiry, whoever asked for it.
      action = event.endedAt().isAfter(session.expiresAt()) ? "session.expire" : "session.close";
    }
    audit.record(
        AuditType.CLOSE,
        action,
        AuditOutcome.SUCCESS,
        session.owner(),
        session.sessionId(),
        session.auditUrl(),
        reason);
  }
}
