package io.browserservice.api.session;

import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.session.ManagedSession.ExpiryReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class SessionReaper {

  private static final Logger log = LoggerFactory.getLogger(SessionReaper.class);

  static final String REAPED_COUNTER_NAME = "browserservice.sessions.reaped";
  static final String ACTIVE_GAUGE_NAME = "browserservice.sessions.active";
  static final String REASON_TAG = "reason";

  private final SessionRegistry registry;
  private final BrowserSessionTracker tracker;
  private final Counter reapedIdle;
  private final Counter reapedAbsolute;

  public SessionReaper(
      SessionRegistry registry, BrowserSessionTracker tracker, MeterRegistry meters) {
    this.registry = registry;
    this.tracker = tracker;
    this.reapedIdle =
        Counter.builder(REAPED_COUNTER_NAME)
            .description("Sessions removed by the reaper, tagged by which TTL fired")
            .tag(REASON_TAG, ExpiryReason.IDLE.wireValue())
            .register(meters);
    this.reapedAbsolute =
        Counter.builder(REAPED_COUNTER_NAME)
            .tag(REASON_TAG, ExpiryReason.ABSOLUTE.wireValue())
            .register(meters);
    meters.gauge(ACTIVE_GAUGE_NAME, registry, SessionRegistry::size);
  }

  @Scheduled(every = "10s")
  public void reap() {
    Instant now = Instant.now();
    for (SessionHandle handle : registry.snapshot()) {
      // Taken per session, not up front: closing an earlier one can be slow, and this one may have
      // been used in the meantime.
      SessionRecord session = handle.record();
      if (session.closed() || !session.isExpired(now)) {
        continue;
      }
      ExpiryReason reason = session.expiryReason(now);
      if (registry.remove(session.id())) {
        tracker.recordReap(session.id(), toClosedReason(reason));
        (reason == ExpiryReason.ABSOLUTE ? reapedAbsolute : reapedIdle).increment();
        log.info(
            "reaped session id={} owner={} browserType={} reason={} idleTtl={}s absoluteTtl={}s",
            session.id(),
            session.owner().value(),
            session.browserType(),
            reason.wireValue(),
            session.idleTtl().toSeconds(),
            session.absoluteTtl().toSeconds());
      }
    }
  }

  private static ClosedReason toClosedReason(ExpiryReason reason) {
    return reason == ExpiryReason.ABSOLUTE
        ? ClosedReason.REAPED_ABSOLUTE
        : ClosedReason.REAPED_IDLE;
  }
}
