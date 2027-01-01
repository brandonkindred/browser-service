package io.browserservice.api.session;

import io.browserservice.api.session.SessionRecord.ExpiryReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Singleton;

/** Counts the sessions that ended because a time limit passed, tagged by which one. */
@Singleton
public class ReapedSessionCounter implements SessionEndedListener {

  static final String NAME = "browserservice.sessions.reaped";
  private static final String REASON_TAG = "reason";

  private final Counter idle;
  private final Counter absolute;

  /** Registers the counters, so that they are reported before anything expires. */
  public ReapedSessionCounter(MeterRegistry meters) {
    this.idle = register(meters, ExpiryReason.IDLE);
    this.absolute = register(meters, ExpiryReason.ABSOLUTE);
  }

  private static Counter register(MeterRegistry meters, ExpiryReason reason) {
    return Counter.builder(NAME)
        .description("Sessions removed by the reaper, tagged by which TTL fired")
        .tag(REASON_TAG, reason.wireValue())
        .register(meters);
  }

  @Override
  public void onSessionEnded(SessionEnded event) {
    if (event.reason() == SessionEnded.Reason.IDLE) {
      idle.increment();
    } else if (event.reason() == SessionEnded.Reason.ABSOLUTE) {
      absolute.increment();
    }
  }
}
