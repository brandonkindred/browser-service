package io.browserservice.api.session;

import io.browserservice.api.session.SessionRecord.ExpiryReason;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import java.time.Instant;
import java.util.Comparator;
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

  static final String ACTIVE_GAUGE_NAME = "browserservice.sessions.active";
  static final String KIND_TAG = "kind";

  private final SessionLifecycle lifecycle;
  private final SessionStore store;
  private final SessionRegistry registry;
  private final ProxySessionCloser proxyCloser;

  public SessionReaper(
      SessionLifecycle lifecycle,
      SessionStore store,
      SessionRegistry registry,
      MeterRegistry meters,
      ProxySessionCloser proxyCloser) {
    this.lifecycle = lifecycle;
    this.store = store;
    this.registry = registry;
    this.proxyCloser = proxyCloser;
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
    // Drivers first: each was registered after its record was stored, so one whose record is not
    // among those read next has been closed.
    List<SessionHandle> drivers = registry.snapshot();
    List<SessionRecord> held = store.listHeld();
    releaseOrphans(drivers, held);
    // /wd/hub last, so that a slow grid delete does not hold up /v1.
    held.stream()
        .sorted(Comparator.comparing(SessionRecord::kind))
        .forEach(session -> reapSafely(session, now));
  }

  // A failure with one session must not keep the others from being reaped.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private void reapSafely(SessionRecord session, Instant now) {
    try {
      if (session.target() instanceof SessionTarget.Grid grid) {
        reapOnGrid(session, grid, now);
      } else {
        reapHeld(session, now);
      }
    } catch (RuntimeException e) {
      log.warn("failed to reap session id={}: {}", session.id(), e.toString());
    }
  }

  // This pod has the browser, so closing it always succeeds.
  private void reapHeld(SessionRecord session, Instant now) {
    boolean running =
        registry.find(session.id()).map(h -> h.binding().isCommandRunning()).orElse(false);
    if (!isDue(session, running, now)) {
      return;
    }
    // The store checks again as it removes, so a session used in the meantime is kept.
    lifecycle
        .expire(session.id(), now, running)
        .ifPresent(
            expired ->
                logReaped(
                    expired.id().toString(),
                    expired,
                    expired.browserType().toString(),
                    expired.expiryReason(running)));
  }

  // The grid has the browser, and may not confirm the delete. The session is then tried again.
  private void reapOnGrid(SessionRecord listed, SessionTarget.Grid grid, Instant now) {
    ProxySession session = registry.find(grid.key(), ProxySession.class).orElse(null);
    // Claimed, so that no new command races the grid delete.
    if (session == null
        || !isDue(listed, session.isCommandRunning(), now)
        || !registry.claim(session)) {
      return;
    }
    try {
      // A command may have arrived before the claim.
      SessionRecord current = store.lookup(listed.id()).found().orElse(null);
      boolean running = session.isCommandRunning();
      if (current != null && isDue(current, running, now)) {
        ExpiryReason reason = current.expiryReason(running);
        if (proxyCloser.expire(session, reason)) {
          logReaped(grid.sessionId(), current, grid.browserName(), reason);
        }
      }
    } finally {
      registry.unclaim(session);
    }
  }

  // The one rule: past a deadline, but a running command leaves only the absolute one.
  private static boolean isDue(SessionRecord session, boolean commandRunning, Instant now) {
    SessionDeadlines deadlines = session.deadlines();
    return deadlines.isExpired(now) && (!commandRunning || deadlines.isPastAbsoluteLimit(now));
  }

  private static void logReaped(
      String id, SessionRecord session, String browserType, ExpiryReason reason) {
    log.info(
        "reaped session id={} owner={} browserType={} reason={} idleTtl={}s absoluteTtl={}s",
        id,
        session.owner().value(),
        browserType,
        reason.wireValue(),
        session.idleTtl().toSeconds(),
        session.absoluteTtl().toSeconds());
  }

  // Quits browsers whose record has gone without them, as a shared store can drop one.
  private void releaseOrphans(List<SessionHandle> drivers, List<SessionRecord> held) {
    Set<UUID> known = held.stream().map(SessionRecord::id).collect(Collectors.toSet());
    for (SessionHandle handle : drivers) {
      if (!known.contains(handle.id()) && lifecycle.discardOrphan(handle.id())) {
        log.info("closed the driver of session id={}, which has no record", handle.id());
      }
    }
  }
}
