package io.browserservice.api.persistence;

import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.persistence.BrowserSessionEntity.Status;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionRegistry;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.event.Observes;
import jakarta.transaction.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.microprofile.config.ConfigProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class BrowserSessionTracker {

  private static final Logger log = LoggerFactory.getLogger(BrowserSessionTracker.class);

  // Must outlast at least two missed renewals by the 30s flushLastUsed job.
  static final Duration LEASE_DURATION = Duration.ofMinutes(2);

  // Random per process: a restarted pod holds none of its predecessor's browsers, so it must not
  // pass for the owner of their rows.
  private final String instanceId = UUID.randomUUID().toString();

  private final SessionRegistry registry;

  public BrowserSessionTracker(SessionRegistry registry) {
    this.registry = registry;
  }

  @Transactional
  public void recordCreate(SessionHandle handle) {
    BrowserSessionEntity entity =
        new BrowserSessionEntity(
            handle.id(),
            handle.browserType().name(),
            Status.ACTIVE,
            handle.isMobile(),
            handle.createdAt(),
            handle.lastUsedAt(),
            handle.expiresAt(),
            (int) handle.idleTtl().toSeconds(),
            (int) handle.absoluteTtl().toSeconds(),
            instanceId,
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
    List<SessionHandle> live = registry.snapshot().stream().filter(h -> !h.isClosed()).toList();
    if (live.isEmpty()) {
      return;
    }
    log.debug("flushLastUsed: renewing leases for {} live sessions", live.size());
    try {
      Instant leaseExpiresAt = Instant.now().plus(LEASE_DURATION);
      for (SessionHandle h : live) {
        // One conditional statement per row: writing back a loaded entity could undo a close or
        // expiry committed in between.
        BrowserSessionEntity.update(
            "lastUsedAt = ?1, expiresAt = ?2, leaseExpiresAt = ?3"
                + " where id = ?4 and ownerId = ?5 and status = ?6",
            h.lastUsedAt(),
            h.expiresAt(),
            leaseExpiresAt,
            h.id(),
            instanceId,
            Status.ACTIVE);
      }
    } catch (RuntimeException e) {
      log.warn("failed to renew leases for {} sessions: {}", live.size(), e.toString());
    }
  }

  // Sessions left ACTIVE in the DB by a prior process can never be operated on again — the
  // in-memory WebDriver they reference is gone. Mark them EXPIRED on startup so the table
  // reflects reality.
  @Transactional
  public void recoverOrphanedActiveSessions(@Observes StartupEvent ev) {
    // A standby region runs against a read-only replica, and its ACTIVE rows belong to the
    // serving region.
    if (isStandby()) {
      log.info("startup: standby, leaving browser_sessions untouched");
      return;
    }
    try {
      log.info("startup: scanning browser_sessions for orphaned ACTIVE rows");
      Instant now = Instant.now();
      List<BrowserSessionEntity> orphans = BrowserSessionEntity.list("status", Status.ACTIVE);
      if (orphans.isEmpty()) {
        return;
      }
      for (BrowserSessionEntity entity : orphans) {
        entity.setStatus(Status.EXPIRED);
        entity.setClosedReason(ClosedReason.ERROR);
        entity.setClosedAt(now);
      }
      log.info(
          "marked {} orphaned ACTIVE browser_sessions rows as EXPIRED on startup", orphans.size());
    } catch (RuntimeException e) {
      log.warn("failed to recover orphaned ACTIVE browser_sessions: {}", e.toString());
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
