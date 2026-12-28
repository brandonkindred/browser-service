package io.browserservice.api.session;

import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.session.SessionRecord.ExpiryReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one place that decides when a session has expired, for {@code /v1} and {@code /wd/hub} alike.
 * A session is not reaped for being idle while one of its commands is running; its absolute limit
 * applies regardless.
 */
@Singleton
public class SessionReaper {

  private static final Logger log = LoggerFactory.getLogger(SessionReaper.class);

  static final String REAPED_COUNTER_NAME = "browserservice.sessions.reaped";
  static final String ACTIVE_GAUGE_NAME = "browserservice.sessions.active";
  static final String REASON_TAG = "reason";
  static final String KIND_TAG = "kind";

  private final SessionLifecycle lifecycle;
  private final SessionStore store;
  private final SessionRegistry registry;
  private final BrowserSessionTracker tracker;
  private final ProxySessionCloser proxyCloser;
  private final Counter reapedIdle;
  private final Counter reapedAbsolute;

  public SessionReaper(
      SessionLifecycle lifecycle,
      SessionStore store,
      SessionRegistry registry,
      BrowserSessionTracker tracker,
      MeterRegistry meters,
      ProxySessionCloser proxyCloser) {
    this.lifecycle = lifecycle;
    this.store = store;
    this.registry = registry;
    this.tracker = tracker;
    this.proxyCloser = proxyCloser;
    this.reapedIdle =
        Counter.builder(REAPED_COUNTER_NAME)
            .description("Sessions removed by the reaper, tagged by which TTL fired")
            .tag(REASON_TAG, ExpiryReason.IDLE.wireValue())
            .register(meters);
    this.reapedAbsolute =
        Counter.builder(REAPED_COUNTER_NAME)
            .tag(REASON_TAG, ExpiryReason.ABSOLUTE.wireValue())
            .register(meters);
    meters.gauge(
        ACTIVE_GAUGE_NAME,
        Tags.of(KIND_TAG, SessionKind.V1.wireValue()),
        registry,
        SessionRegistry::size);
    meters.gauge(
        ACTIVE_GAUGE_NAME,
        Tags.of(KIND_TAG, SessionKind.WD_HUB.wireValue()),
        registry,
        r -> r.proxySessions().size());
  }

  @Scheduled(every = "10s")
  public void reap() {
    Instant now = Instant.now();
    try {
      reapHeld(now);
    } finally {
      // Last, so that a slow grid delete does not hold up /v1, but even if /v1 failed.
      reapProxied(now);
    }
  }

  private void reapHeld(Instant now) {
    // Drivers first: each was registered after its record was stored, so one whose record is not
    // among those read next has been closed.
    List<SessionHandle> drivers = registry.snapshot();
    List<SessionRecord> held = store.listHeld();
    for (SessionRecord session : held) {
      if (!session.isExpired(now)) {
        continue;
      }
      boolean running =
          registry.find(session.id()).map(h -> h.binding().isCommandRunning()).orElse(false);
      if (running && !now.isAfter(session.createdAt().plus(session.absoluteTtl()))) {
        continue;
      }
      // The store checks again as it removes, so a session used in the meantime is kept.
      lifecycle
          .expire(session.id(), now)
          .ifPresent(
              expired -> {
                ExpiryReason reason = running ? ExpiryReason.ABSOLUTE : expired.expiryReason(now);
                tracker.recordReap(expired.id(), toClosedReason(reason));
                reaped(
                    expired.id().toString(),
                    expired.owner(),
                    expired.browserType().toString(),
                    reason,
                    expired.idleTtl(),
                    expired.absoluteTtl());
              });
    }
    releaseOrphans(drivers, held);
  }

  private void reapProxied(Instant now) {
    for (ProxySession session : registry.proxySessions()) {
      // Claimed, so that no new command races the grid delete.
      if (!isDue(session, now) || !registry.claim(session)) {
        continue;
      }
      try {
        // A command may have arrived before the claim.
        if (isDue(session, now)) {
          ExpiryReason reason =
              session.isCommandRunning() ? ExpiryReason.ABSOLUTE : session.expiryReason();
          if (proxyCloser.expire(session, reason)) {
            reaped(
                session.sessionId(),
                session.owner(),
                session.browserType(),
                reason,
                session.idleTtl(),
                session.absoluteTtl());
          }
        }
      } finally {
        registry.unclaim(session);
      }
    }
  }

  private static boolean isDue(ProxySession session, Instant now) {
    return session.isExpired(now)
        && (!session.isCommandRunning() || session.isPastAbsoluteLimit(now));
  }

  private void reaped(
      String id,
      CallerId owner,
      String browserType,
      ExpiryReason reason,
      Duration idleTtl,
      Duration absoluteTtl) {
    (reason == ExpiryReason.ABSOLUTE ? reapedAbsolute : reapedIdle).increment();
    log.info(
        "reaped session id={} owner={} browserType={} reason={} idleTtl={}s absoluteTtl={}s",
        id,
        owner.value(),
        browserType,
        reason.wireValue(),
        idleTtl.toSeconds(),
        absoluteTtl.toSeconds());
  }

  // Quits browsers whose record has gone without them, as a shared store can drop one.
  private void releaseOrphans(List<SessionHandle> drivers, List<SessionRecord> held) {
    Set<UUID> known = held.stream().map(SessionRecord::id).collect(Collectors.toSet());
    for (SessionHandle handle : drivers) {
      if (!known.contains(handle.id())
          && store.lookup(handle.id()) instanceof SessionLookup.Missing
          && registry.remove(handle.id())) {
        log.info("closed the driver of session id={}, which has no record", handle.id());
      }
    }
  }

  private static ClosedReason toClosedReason(ExpiryReason reason) {
    return reason == ExpiryReason.ABSOLUTE
        ? ClosedReason.REAPED_ABSOLUTE
        : ClosedReason.REAPED_IDLE;
  }
}
