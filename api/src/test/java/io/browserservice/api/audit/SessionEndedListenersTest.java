package io.browserservice.api.audit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.persistence.SessionEndedRowListener;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionEvents;
import io.browserservice.api.session.SessionKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SessionEndedListenersTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  private final SessionAudit audit = mock(SessionAudit.class);
  private final BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);

  private static SessionEnded ended(
      SessionKind kind, SessionEnded.Reason reason, long secondsLeft) {
    Instant now = Instant.now();
    return new SessionEnded(
        kind,
        UUID.randomUUID(),
        new SessionEnded.Details(
            "abc", ALICE, "CHROME", "https://example.com", now.plusSeconds(secondsLeft)),
        reason,
        now,
        null);
  }

  @ParameterizedTest
  @CsvSource({
    "V1, CLIENT_CLOSED, 60, session.close,",
    "V1, CAPTURE_FINISHED, 60, session.close,",
    "V1, IDLE, -1, session.expire,",
    "V1, CLIENT_CLOSED, -1, session.expire,",
    "WD_HUB, CLIENT_CLOSED, -1, wd.session.close,",
    "WD_HUB, IDLE, -1, wd.session.expire, idle",
    "WD_HUB, ABSOLUTE, -1, wd.session.expire, absolute"
  })
  void closeIsAudited(
      SessionKind kind, SessionEnded.Reason reason, long left, String action, String detail) {
    new SessionEndedAuditListener(audit).onSessionEnded(ended(kind, reason, left));

    verify(audit)
        .record(
            AuditType.CLOSE,
            action,
            AuditOutcome.SUCCESS,
            ALICE,
            "abc",
            "https://example.com",
            detail);
  }

  @Test
  void orphanIsNeitherAuditedNorWritten() {
    SessionEnded orphan =
        new SessionEnded(
            SessionKind.V1,
            UUID.randomUUID(),
            null,
            SessionEnded.Reason.ORPHANED,
            Instant.now(),
            null);

    new SessionEndedAuditListener(audit).onSessionEnded(orphan);
    new SessionEndedRowListener(tracker).onSessionEnded(orphan);

    verifyNoInteractions(audit, tracker);
  }

  @Test
  void captureRowIsClosedWhenTheCaptureEnds() {
    SessionEnded event = ended(SessionKind.V1, SessionEnded.Reason.CAPTURE_FINISHED, 60);

    new SessionEndedRowListener(tracker).onSessionEnded(event);

    verify(tracker).recordClientClose(event.id());
  }

  @Test
  void databaseFailureDoesNotStopTheAuditEvent() {
    SessionEnded event = ended(SessionKind.V1, SessionEnded.Reason.CLIENT_CLOSED, 60);
    doThrow(new IllegalStateException("no database")).when(tracker).recordClientClose(any());

    new SessionEvents(
            List.of(new SessionEndedRowListener(tracker), new SessionEndedAuditListener(audit)))
        .publish(event);

    verify(audit).record(any(), any(), any(), any(), any(), any(), any());
  }
}
