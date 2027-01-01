package io.browserservice.api.persistence;

import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionEndedListener;
import jakarta.inject.Singleton;

/** Closes the {@code browser_sessions} row of a session that ends. */
@Singleton
public class SessionEndedRowListener implements SessionEndedListener {

  private final BrowserSessionTracker tracker;

  /** Takes the writer of the rows. */
  public SessionEndedRowListener(BrowserSessionTracker tracker) {
    this.tracker = tracker;
  }

  @Override
  public void onSessionEnded(SessionEnded event) {
    switch (event.reason()) {
      // A capture ends when the client's request does.
      case CLIENT_CLOSED, CAPTURE_FINISHED -> tracker.recordClientClose(event.id());
      case IDLE -> tracker.recordReap(event.id(), ClosedReason.REAPED_IDLE);
      case ABSOLUTE -> tracker.recordReap(event.id(), ClosedReason.REAPED_ABSOLUTE);
      // An orphan's row is left to its lease running out.
      default -> {}
    }
  }
}
