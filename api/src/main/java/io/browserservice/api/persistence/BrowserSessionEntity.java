package io.browserservice.api.persistence;

import io.browserservice.api.session.SessionKind;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "browser_sessions")
public class BrowserSessionEntity extends PanacheEntityBase {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "browser_type", nullable = false, length = 32)
  private String browserType;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 16)
  private Status status;

  @Column(name = "is_mobile", nullable = false)
  private boolean mobile;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "last_used_at", nullable = false)
  private Instant lastUsedAt;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  @Column(name = "closed_at")
  private Instant closedAt;

  @Enumerated(EnumType.STRING)
  @Column(name = "closed_reason", length = 32)
  private ClosedReason closedReason;

  @Column(name = "idle_ttl_secs", nullable = false)
  private int idleTtlSecs;

  @Column(name = "absolute_ttl_secs", nullable = false)
  private int absoluteTtlSecs;

  // Both are null on rows written by a release that predates them.
  @Column(name = "owner_id", length = 64)
  private String ownerId;

  @Column(name = "lease_expires_at")
  private Instant leaseExpiresAt;

  @Enumerated(EnumType.STRING)
  @Column(name = "session_kind", nullable = false, length = 16)
  private SessionKind kind;

  protected BrowserSessionEntity() {}

  public BrowserSessionEntity(
      UUID id,
      SessionKind kind,
      String browserType,
      Status status,
      boolean mobile,
      Instant createdAt,
      Instant lastUsedAt,
      Instant expiresAt,
      int idleTtlSecs,
      int absoluteTtlSecs,
      String ownerId,
      Instant leaseExpiresAt) {
    this.id = id;
    this.kind = kind;
    this.browserType = browserType;
    this.status = status;
    this.mobile = mobile;
    this.createdAt = createdAt;
    this.lastUsedAt = lastUsedAt;
    this.expiresAt = expiresAt;
    this.idleTtlSecs = idleTtlSecs;
    this.absoluteTtlSecs = absoluteTtlSecs;
    this.ownerId = ownerId;
    this.leaseExpiresAt = leaseExpiresAt;
  }

  public UUID getId() {
    return id;
  }

  public SessionKind getKind() {
    return kind;
  }

  public String getBrowserType() {
    return browserType;
  }

  public Status getStatus() {
    return status;
  }

  public boolean isMobile() {
    return mobile;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getLastUsedAt() {
    return lastUsedAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public Instant getClosedAt() {
    return closedAt;
  }

  public ClosedReason getClosedReason() {
    return closedReason;
  }

  public int getIdleTtlSecs() {
    return idleTtlSecs;
  }

  public int getAbsoluteTtlSecs() {
    return absoluteTtlSecs;
  }

  public String getOwnerId() {
    return ownerId;
  }

  public Instant getLeaseExpiresAt() {
    return leaseExpiresAt;
  }

  public void setStatus(Status status) {
    this.status = status;
  }

  public void setLastUsedAt(Instant lastUsedAt) {
    this.lastUsedAt = lastUsedAt;
  }

  public void setExpiresAt(Instant expiresAt) {
    this.expiresAt = expiresAt;
  }

  public void setClosedAt(Instant closedAt) {
    this.closedAt = closedAt;
  }

  public void setClosedReason(ClosedReason closedReason) {
    this.closedReason = closedReason;
  }

  public enum Status {
    ACTIVE,
    CLOSED,
    EXPIRED
  }

  public enum ClosedReason {
    CLIENT,
    REAPED_IDLE,
    REAPED_ABSOLUTE,
    ERROR
  }
}
