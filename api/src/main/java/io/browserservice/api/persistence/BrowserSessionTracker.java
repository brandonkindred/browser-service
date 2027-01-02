package io.browserservice.api.persistence;

import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.persistence.BrowserSessionEntity.Status;
import io.browserservice.api.session.ProxySession;
import io.browserservice.api.session.SessionKind;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.panache.common.Parameters;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.microprofile.config.ConfigProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class BrowserSessionTracker {

  private static final Logger log = LoggerFactory.getLogger(BrowserSessionTracker.class);

  // Must outlast at least two missed renewals by the 30s flushLastUsed job.
  static final Duration LEASE_DURATION = Duration.ofMinutes(2);

  private final SessionStore store;

  private final SessionRegistry registry;

  public BrowserSessionTracker(SessionStore store, SessionRegistry registry) {
    this.store = store;
    this.registry = registry;
  }

  @Transactional
  public void recordCreate(SessionRecord session) {
    persist(session, SessionKind.V1);
  }

  /**
   * Records the session behind a capture. A database failure is logged and not thrown, so that it
   * does not fail the capture.
   */
  public void recordCapture(SessionRecord session) {
    // Not @Transactional: the insert can fail at commit, which the catch has to cover.
    try {
      QuarkusTransaction.requiringNew().run(() -> persist(session, SessionKind.CAPTURE));
    } catch (RuntimeException e) {
      log.warn("failed to record capture session {}: {}", session.id(), e.toString());
    }
  }

  private void persist(SessionRecord session, SessionKind kind) {
    BrowserSessionEntity entity =
        new BrowserSessionEntity(
            session.id(),
            kind,
            session.target().browserName(),
            Status.ACTIVE,
            session.mobile(),
            session.createdAt(),
            session.lastUsedAt(),
            session.expiresAt(),
            (int) session.idleTtl().toSeconds(),
            (int) session.absoluteTtl().toSeconds(),
            store.podId(),
            Instant.now().plus(LEASE_DURATION));
    entity.persist();
  }

  @Transactional
  public void recordProxyCreate(ProxySession session) {
    BrowserSessionEntity entity =
        new BrowserSessionEntity(
            session.rowId(),
            SessionKind.WD_HUB,
            session.browserType(),
            Status.ACTIVE,
            false,
            session.createdAt(),
            session.lastUsedAt(),
            session.expiresAt(),
            (int) session.idleTtl().toSeconds(),
            (int) session.absoluteTtl().toSeconds(),
            store.podId(),
            Instant.now().plus(LEASE_DURATION));
    entity.persist();
  }

  @Transactional
  public void recordClientClose(UUID id) {
    try {
      updateClosed(id, Status.CLOSED, ClosedReason.CLIENT);
    } catch (RuntimeException e) {
      log.warn("failed to record client close for session {}: {}", id, e.toString());
    }
  }

  @Transactional
  public void recordReap(UUID id, ClosedReason reason) {
    try {
      updateClosed(id, Status.EXPIRED, reason);
    } catch (RuntimeException e) {
      log.warn("failed to record reap for session {}: {}", id, e.toString());
    }
  }

  // Also renews the leases, which tell live sessions from abandoned ones.
  @Scheduled(every = "30s")
  @Transactional
  public void flushLastUsed() {
    if (isStandby()) {
      return;
    }
    try {
      // /wd/hub records are renewed from the registry, below.
      List<SessionRecord> live =
          store.listHeld().stream().filter(s -> s.kind() == SessionKind.V1).toList();
      List<ProxySession> proxied = registry.proxySessions();
      if (live.isEmpty() && proxied.isEmpty()) {
        return;
      }
      log.debug(
          "flushLastUsed: renewing leases for {} live sessions", live.size() + proxied.size());
      Instant leaseExpiresAt = Instant.now().plus(LEASE_DURATION);
      for (SessionRecord listed : live) {
        // Read as each row is written, so a command run during the earlier updates is not missed.
        Optional<SessionRecord> current = store.lookup(listed.id()).found();
        if (current.isEmpty()) {
          continue;
        }
        SessionRecord session = current.get();
        renew(session.id(), session.lastUsedAt(), session.expiresAt(), leaseExpiresAt);
      }
      for (ProxySession session : proxied) {
        renew(session.rowId(), session.lastUsedAt(), session.expiresAt(), leaseExpiresAt);
      }
    } catch (RuntimeException e) {
      log.warn("failed to renew session leases: {}", e.toString());
    }
  }

  // One conditional statement per row: writing back a loaded entity could undo a close or expiry
  // committed in between.
  private void renew(UUID id, Instant lastUsedAt, Instant expiresAt, Instant leaseExpiresAt) {
    BrowserSessionEntity.update(
        "lastUsedAt = ?1, expiresAt = ?2, leaseExpiresAt = ?3"
            + " where id = ?4 and ownerId = ?5 and status = ?6",
        lastUsedAt,
        expiresAt,
        leaseExpiresAt,
        id,
        store.podId(),
        Status.ACTIVE);
  }

  // An abandoned session can never be operated on again: the in-memory WebDriver it references is
  // gone. Startup alone is not enough, as a crashed pod's lease may still be current then.
  @Transactional
  public void recoverOrphanedActiveSessions(@Observes StartupEvent ev) {
    expireAbandonedSessions();
  }

  @Scheduled(every = "60s")
  @Transactional
  public void expireAbandonedSessions() {
    // A standby region runs against a read-only replica, and its ACTIVE rows belong to the
    // serving region.
    if (isStandby()) {
      return;
    }
    try {
      Instant now = Instant.now();
      // Rows without a lease come from a release that predates it, which may still be running and
      // writes expires_at only every 30s, hence the same margin as a lease.
      String abandoned =
          "status = :active and (leaseExpiresAt < :now"
              + " or (leaseExpiresAt is null and expiresAt < :legacyCutoff))";
      Parameters params =
          Parameters.with("expired", Status.EXPIRED)
              .and("reason", ClosedReason.ERROR)
              .and("now", now)
              .and("active", Status.ACTIVE)
              .and("legacyCutoff", now.minus(LEASE_DURATION));
      // This pod's own live sessions can have lapsed leases until the next renewal, for example
      // after a database outage.
      List<UUID> live = new ArrayList<>(store.listHeld().stream().map(SessionRecord::id).toList());
      registry.proxySessions().forEach(session -> live.add(session.rowId()));
      if (!live.isEmpty()) {
        abandoned += " and id not in :live";
        params.and("live", live);
      }
      // One conditional statement, so a lease renewed concurrently by its owner is not expired.
      int expired =
          BrowserSessionEntity.update(
              "status = :expired, closedReason = :reason, closedAt = :now where " + abandoned,
              params);
      if (expired > 0) {
        log.info("marked {} abandoned browser_sessions rows as EXPIRED", expired);
      }
    } catch (RuntimeException e) {
      log.warn("failed to expire abandoned browser_sessions: {}", e.toString());
    }
  }

  private static boolean isStandby() {
    return ConfigProvider.getConfig()
        .getOptionalValue("browserservice.standby", Boolean.class)
        .orElse(false);
  }

  private void updateClosed(UUID id, Status status, ClosedReason reason) {
    Optional<BrowserSessionEntity> maybe = BrowserSessionEntity.findByIdOptional(id);
    if (maybe.isEmpty()) {
      log.warn("no browser_sessions row found for id={} while recording {}", id, status);
      return;
    }
    BrowserSessionEntity entity = maybe.get();
    if (entity.getStatus() != Status.ACTIVE) {
      return;
    }
    entity.setStatus(status);
    entity.setClosedReason(reason);
    entity.setClosedAt(Instant.now());
  }
}
