package io.browserservice.api.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.persistence.BrowserSessionEntity.Status;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.ProxySession;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionKind;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionReaper;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Flyway migrations and session tracking against PostgreSQL. Needs Docker. */
@QuarkusTest
@QuarkusTestResource(
    value = BrowserSessionRepositoryIT.Postgres.class,
    restrictToAnnotatedClass = true)
@TestProfile(BrowserSessionRepositoryIT.PostgresProfile.class)
class BrowserSessionRepositoryIT {

  private static final Duration LONG_TTL = Duration.ofMinutes(30);
  private static final Duration ELAPSED_TTL = Duration.ofSeconds(-1);

  @Inject Flyway flyway;

  @Inject BrowserSessionTracker tracker;

  @Inject SessionRegistry registry;

  @Inject SessionLifecycle lifecycle;

  @Inject SessionReaper reaper;

  @Inject DataSource dataSource;

  @Test
  void migrationsApplyToCleanDatabase() {
    assertThat(Arrays.stream(flyway.info().applied()).map(m -> m.getVersion().getVersion()))
        .containsExactly("1", "2", "3", "4");
    assertThat(flyway.info().pending()).isEmpty();
  }

  @Test
  void toleratesMigrationsFromALaterRelease() {
    assertThat(flyway.getConfiguration().getIgnoreMigrationPatterns())
        .anyMatch(pattern -> pattern.toString().equalsIgnoreCase("*:future"));
  }

  @Test
  void createRecordsActiveSession() {
    SessionRecord handle = newSession(LONG_TTL, LONG_TTL);

    tracker.recordCreate(handle);

    BrowserSessionEntity row = load(handle);
    assertThat(row.getStatus()).isEqualTo(Status.ACTIVE);
    assertThat(row.getBrowserType()).isEqualTo("CHROME");
    assertThat(row.isMobile()).isFalse();
    assertThat(row.getIdleTtlSecs()).isEqualTo(1800);
    assertThat(row.getAbsoluteTtlSecs()).isEqualTo(1800);
    // TIMESTAMPTZ keeps microseconds.
    assertThat(row.getCreatedAt()).isCloseTo(handle.createdAt(), within(1, ChronoUnit.MILLIS));
    assertThat(row.getExpiresAt()).isCloseTo(handle.expiresAt(), within(1, ChronoUnit.MILLIS));
    assertThat(row.getClosedAt()).isNull();
    assertThat(row.getClosedReason()).isNull();
  }

  @Test
  void createRecordsOwnerAndLease() {
    SessionRecord first = newSession(LONG_TTL, LONG_TTL);
    SessionRecord second = newSession(LONG_TTL, LONG_TTL);
    Instant before = Instant.now();

    tracker.recordCreate(first);
    tracker.recordCreate(second);

    Instant after = Instant.now();
    BrowserSessionEntity row = load(first);
    assertThat(row.getOwnerId()).isNotBlank().isEqualTo(load(second).getOwnerId());
    assertThat(row.getLeaseExpiresAt())
        .isBetween(
            before.plus(BrowserSessionTracker.LEASE_DURATION).minusMillis(1),
            after.plus(BrowserSessionTracker.LEASE_DURATION).plusMillis(1));
  }

  @Test
  void ownerAndLeaseColumnsAreNullableAndIndexed() throws SQLException {
    try (Connection db = dataSource.getConnection()) {
      assertThat(
              strings(
                  db,
                  "SELECT column_name || ' ' || is_nullable FROM information_schema.columns"
                      + " WHERE table_schema = 'public' AND table_name = 'browser_sessions'"
                      + " AND column_name IN ('owner_id', 'lease_expires_at') ORDER BY 1"))
          .containsExactly("lease_expires_at YES", "owner_id YES");
      assertThat(
              strings(
                  db,
                  "SELECT indexdef FROM pg_indexes WHERE schemaname = 'public'"
                      + " AND indexname = 'idx_browser_sessions_status_lease'"))
          .singleElement()
          .asString()
          .contains("(status, lease_expires_at)");
    }
  }

  @Test
  void migrationKeepsExistingRowsAndPreviousReleaseStillRuns(@TempDir Path previousMigrations)
      throws SQLException, IOException {
    // The migrations the previous release ships.
    for (String name :
        List.of("V1__create_browser_sessions.sql", "V2__make_environment_nullable.sql")) {
      try (InputStream sql = getClass().getResourceAsStream("/db/migration/" + name)) {
        Files.copy(sql, previousMigrations.resolve(name));
      }
    }
    FluentConfiguration previous =
        upgradeSchema().locations("filesystem:" + previousMigrations.toAbsolutePath());
    previous.load().migrate();

    try (Connection db = dataSource.getConnection()) {
      UUID before = insertAsPreviousRelease(db);
      upgradeSchema().load().migrate();
      UUID after = insertAsPreviousRelease(db);

      assertThat(
              strings(
                  db,
                  "SELECT id::text FROM upgrade.browser_sessions"
                      + " WHERE owner_id IS NULL AND lease_expires_at IS NULL"))
          .containsExactlyInAnyOrder(before.toString(), after.toString());
      assertThat(strings(db, "SELECT DISTINCT session_kind FROM upgrade.browser_sessions"))
          .containsExactly("V1");
    }

    // The previous release restarting. Quarkus rejects migrations it does not know unless told
    // otherwise, so it needs QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS=true.
    assertThat(previous.ignoreMigrationPatterns("*:future").load().migrate().migrationsExecuted)
        .isZero();
  }

  @Test
  void proxySessionRowIsRenewedWhileLiveAndKeptFromRecovery() {
    ProxySession proxy = proxySession();
    registry.acquirePermit();
    registry.register(proxy);
    try {
      tracker.recordProxyCreate(proxy);
      BrowserSessionEntity row = load(proxy.rowId());
      assertThat(row.getKind()).isEqualTo(SessionKind.WD_HUB);
      assertThat(row.getBrowserType()).isEqualTo("FIREFOX");
      Instant lapsed = Instant.now().minusSeconds(1);
      setColumns(proxy.rowId(), "leaseExpiresAt = ?1", lapsed);

      tracker.expireAbandonedSessions();
      assertThat(load(proxy.rowId()).getStatus()).isEqualTo(Status.ACTIVE);
      tracker.flushLastUsed();
      assertThat(load(proxy.rowId()).getLeaseExpiresAt()).isAfter(Instant.now());
    } finally {
      registry.remove(proxy.key());
    }

    tracker.recordClientClose(proxy.rowId());
    assertClosed(load(proxy.rowId()), Status.CLOSED, ClosedReason.CLIENT);
  }

  private static ProxySession proxySession() {
    ProxySession proxy = mock(ProxySession.class);
    UUID id = UUID.randomUUID();
    Instant now = Instant.now();
    when(proxy.rowId()).thenReturn(id);
    when(proxy.key()).thenReturn("wd:" + id);
    when(proxy.closeOnce()).thenReturn(true);
    when(proxy.browserType()).thenReturn("FIREFOX");
    when(proxy.createdAt()).thenReturn(now);
    when(proxy.lastUsedAt()).thenReturn(now);
    when(proxy.expiresAt()).thenReturn(now.plus(LONG_TTL));
    when(proxy.idleTtl()).thenReturn(LONG_TTL);
    when(proxy.absoluteTtl()).thenReturn(LONG_TTL);
    return proxy;
  }

  @Test
  void captureRowIsToldApartAndClosedWhenTheCaptureEnds() {
    SessionRecord capture =
        SessionRecord.open(
            CallerId.of("test-tenant", "alice"), BrowserType.CHROME, LONG_TTL, LONG_TTL);
    registry.acquirePermit();
    tracker.recordCapture(capture);
    lifecycle.open(
        capture,
        new SessionHandle(capture.id(), DriverFactory.StartedDriver.unleased(mock(Browser.class))));

    assertThat(load(capture.id()).getKind()).isEqualTo(SessionKind.CAPTURE);
    assertThat(load(capture.id()).getStatus()).isEqualTo(Status.ACTIVE);

    lifecycle.close(capture.id(), SessionEnded.Reason.CAPTURE_FINISHED);

    assertClosed(load(capture.id()), Status.CLOSED, ClosedReason.CLIENT);
  }

  @Test
  void databaseFailureWhileRecordingCaptureIsNotThrown() {
    SessionRecord capture =
        SessionRecord.open(
            CallerId.of("test-tenant", "alice"), BrowserType.CHROME, LONG_TTL, LONG_TTL);
    tracker.recordCapture(capture);

    // The second insert breaks the primary key, which the database reports at commit.
    assertThatCode(() -> tracker.recordCapture(capture)).doesNotThrowAnyException();
  }

  @Test
  void clientCloseRecordsReason() {
    SessionRecord handle = newSession(LONG_TTL, LONG_TTL);
    tracker.recordCreate(handle);

    tracker.recordClientClose(handle.id());

    assertClosed(load(handle), Status.CLOSED, ClosedReason.CLIENT);
  }

  @Test
  void reaperExpiresIdleSession() {
    SessionRecord handle = register(newSession(ELAPSED_TTL, LONG_TTL));

    reaper.reap();

    assertClosed(load(handle), Status.EXPIRED, ClosedReason.REAPED_IDLE);
  }

  @Test
  void reaperExpiresSessionPastAbsoluteTtl() {
    SessionRecord handle = register(newSession(LONG_TTL, ELAPSED_TTL));

    reaper.reap();

    assertClosed(load(handle), Status.EXPIRED, ClosedReason.REAPED_ABSOLUTE);
  }

  @Test
  void startupRecoveryLeavesCurrentLeaseAlone() {
    SessionRecord handle = newSession(LONG_TTL, LONG_TTL);
    tracker.recordCreate(handle);
    // The lease decides, even when expires_at has passed.
    setColumns(handle, "expiresAt = ?1", Instant.now().minus(Duration.ofHours(1)));

    tracker.recoverOrphanedActiveSessions(new StartupEvent());

    assertThat(load(handle).getStatus()).isEqualTo(Status.ACTIVE);
  }

  @Test
  void startupRecoveryExpiresLapsedActiveRowsOnly() {
    SessionRecord abandoned = newSession(LONG_TTL, LONG_TTL);
    SessionRecord closed = newSession(LONG_TTL, LONG_TTL);
    tracker.recordCreate(abandoned);
    tracker.recordCreate(closed);
    tracker.recordClientClose(closed.id());
    lapseLease(abandoned);
    lapseLease(closed);

    tracker.recoverOrphanedActiveSessions(new StartupEvent());

    assertClosed(load(abandoned), Status.EXPIRED, ClosedReason.ERROR);
    assertClosed(load(closed), Status.CLOSED, ClosedReason.CLIENT);
  }

  @Test
  void recoveryExpiresRowsWithoutLeaseOncePastExpiresAt() {
    SessionRecord past = newSession(LONG_TTL, LONG_TTL);
    SessionRecord justPast = newSession(LONG_TTL, LONG_TTL);
    SessionRecord future = newSession(LONG_TTL, LONG_TTL);
    Stream.of(past, justPast, future).forEach(tracker::recordCreate);
    String preMigration = "ownerId = null, leaseExpiresAt = null, expiresAt = ?1";
    setColumns(past, preMigration, Instant.now().minus(Duration.ofHours(1)));
    // The previous release may not have flushed this session's latest activity yet.
    setColumns(justPast, preMigration, Instant.now().minusSeconds(5));
    setColumns(future, preMigration, Instant.now().plus(LONG_TTL));

    tracker.expireAbandonedSessions();

    assertClosed(load(past), Status.EXPIRED, ClosedReason.ERROR);
    assertThat(load(justPast).getStatus()).isEqualTo(Status.ACTIVE);
    assertThat(load(future).getStatus()).isEqualTo(Status.ACTIVE);
  }

  @Test
  void overlappingInstanceExpiresSessionOnlyAfterItsLeaseLapses() {
    SessionRecord handle = register(newSession(LONG_TTL, LONG_TTL));
    // A second pod on the same database, with its own instance id and no sessions.
    BrowserSessionTracker other = new BrowserSessionTracker(new InMemorySessionStore(), registry);
    Runnable otherStarts =
        () ->
            QuarkusTransaction.requiringNew()
                .run(() -> other.recoverOrphanedActiveSessions(new StartupEvent()));

    otherStarts.run();
    assertThat(load(handle).getStatus()).isEqualTo(Status.ACTIVE);

    // The owner stops renewing, as after a crash.
    lapseLease(handle);
    otherStarts.run();
    assertClosed(load(handle), Status.EXPIRED, ClosedReason.ERROR);
  }

  @Test
  void recoveryLeavesOwnLiveSessionWithLapsedLeaseAlone() {
    SessionRecord handle = register(newSession(LONG_TTL, LONG_TTL));
    lapseLease(handle);

    tracker.expireAbandonedSessions();

    assertThat(load(handle).getStatus()).isEqualTo(Status.ACTIVE);
  }

  @Test
  void recoveryDoesNotOverrideConcurrentRenewal() throws Exception {
    SessionRecord handle = newSession(LONG_TTL, LONG_TTL);
    tracker.recordCreate(handle);
    lapseLease(handle);

    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Connection owner = dataSource.getConnection();
        Statement statement = owner.createStatement()) {
      owner.setAutoCommit(false);
      statement.executeUpdate(
          "UPDATE browser_sessions SET lease_expires_at = now() + interval '2 minutes'"
              + " WHERE id = '"
              + handle.id()
              + "'");
      Future<?> recovery = executor.submit(tracker::expireAbandonedSessions);
      // Commit only once recovery is waiting on the renewed row.
      long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (strings(statement.getConnection(), "SELECT 1::text FROM pg_locks WHERE NOT granted")
          .isEmpty()) {
        assertThat(System.nanoTime()).isLessThan(deadline);
        Thread.sleep(20);
      }
      owner.commit();
      recovery.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }

    assertThat(load(handle).getStatus()).isEqualTo(Status.ACTIVE);
  }

  @Test
  void standbyDoesNotExpireSessions() {
    SessionRecord handle = newSession(LONG_TTL, LONG_TTL);
    tracker.recordCreate(handle);
    lapseLease(handle);

    System.setProperty("browserservice.standby", "true");
    try {
      tracker.recoverOrphanedActiveSessions(new StartupEvent());
      tracker.expireAbandonedSessions();
    } finally {
      System.clearProperty("browserservice.standby");
    }

    assertThat(load(handle).getStatus()).isEqualTo(Status.ACTIVE);
  }

  @Test
  void flushRenewsLeaseOfLiveSession() {
    SessionRecord handle = register(newSession(LONG_TTL, LONG_TTL));
    // Lapsed, as after a database outage, with the activity columns out of date too.
    Instant stale = Instant.now().minus(Duration.ofHours(1));
    setColumns(handle, "leaseExpiresAt = ?1, lastUsedAt = ?1, expiresAt = ?1", stale);
    Instant before = Instant.now();

    tracker.flushLastUsed();

    Instant after = Instant.now();
    BrowserSessionEntity row = load(handle);
    assertThat(row.getLeaseExpiresAt())
        .isBetween(
            before.plus(BrowserSessionTracker.LEASE_DURATION).minusMillis(1),
            after.plus(BrowserSessionTracker.LEASE_DURATION).plusMillis(1));
    assertThat(row.getLastUsedAt()).isCloseTo(handle.lastUsedAt(), within(1, ChronoUnit.MILLIS));
    assertThat(row.getExpiresAt()).isCloseTo(handle.expiresAt(), within(1, ChronoUnit.MILLIS));
  }

  @Test
  void leaseOutlastsTwoMissedRenewals() throws NoSuchMethodException {
    Scheduled schedule =
        BrowserSessionTracker.class.getMethod("flushLastUsed").getAnnotation(Scheduled.class);
    Duration interval = Duration.parse("PT" + schedule.every());

    // Two missed runs put the next successful one three intervals after the last.
    assertThat(BrowserSessionTracker.LEASE_DURATION).isGreaterThan(interval.multipliedBy(3));
  }

  @Test
  void flushLeavesRowsOwnedByOthers() {
    SessionRecord otherPod = register(newSession(LONG_TTL, LONG_TTL));
    SessionRecord noOwner = register(newSession(LONG_TTL, LONG_TTL));
    Instant lease = Instant.now().plusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
    setColumns(otherPod, "ownerId = 'other-pod', leaseExpiresAt = ?1", lease);
    setColumns(noOwner, "ownerId = null, leaseExpiresAt = ?1", lease);

    tracker.flushLastUsed();

    assertThat(load(otherPod).getLeaseExpiresAt()).isEqualTo(lease);
    assertThat(load(noOwner).getLeaseExpiresAt()).isEqualTo(lease);
  }

  @Test
  void flushDoesNotRenewOrReviveClosedRows() {
    // Another instance can close the row while this one still holds the browser.
    SessionRecord handle = register(newSession(LONG_TTL, LONG_TTL));
    tracker.recordReap(handle.id(), ClosedReason.ERROR);
    Instant lease = load(handle).getLeaseExpiresAt();

    tracker.flushLastUsed();

    BrowserSessionEntity row = load(handle);
    assertClosed(row, Status.EXPIRED, ClosedReason.ERROR);
    assertThat(row.getLeaseExpiresAt()).isEqualTo(lease);
  }

  @Test
  void standbyDoesNotRenewLeases() {
    SessionRecord handle = register(newSession(LONG_TTL, LONG_TTL));
    Instant lease = Instant.now().plusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
    setColumns(handle, "leaseExpiresAt = ?1", lease);

    System.setProperty("browserservice.standby", "true");
    try {
      tracker.flushLastUsed();
    } finally {
      System.clearProperty("browserservice.standby");
    }

    assertThat(load(handle).getLeaseExpiresAt()).isEqualTo(lease);
  }

  private static void lapseLease(SessionRecord handle) {
    setColumns(handle, "leaseExpiresAt = ?1", Instant.now().minusSeconds(1));
  }

  private static void setColumns(SessionRecord handle, String assignments, Instant value) {
    setColumns(handle.id(), assignments, value);
  }

  private static void setColumns(UUID id, String assignments, Instant value) {
    QuarkusTransaction.requiringNew()
        .run(() -> BrowserSessionEntity.update(assignments + " where id = ?2", value, id));
  }

  private FluentConfiguration upgradeSchema() {
    return Flyway.configure().dataSource(dataSource).schemas("upgrade");
  }

  // The columns the previous release inserts, then leaves the rest to their defaults.
  private static UUID insertAsPreviousRelease(Connection db) throws SQLException {
    UUID id = UUID.randomUUID();
    try (Statement statement = db.createStatement()) {
      statement.executeUpdate(
          "INSERT INTO upgrade.browser_sessions (id, browser_type, status, is_mobile, created_at,"
              + " last_used_at, expires_at, idle_ttl_secs, absolute_ttl_secs) VALUES ('"
              + id
              + "', 'CHROME', 'ACTIVE', false, now(), now(), now(), 300, 1800)");
    }
    return id;
  }

  private static List<String> strings(Connection db, String query) throws SQLException {
    try (Statement statement = db.createStatement();
        ResultSet rows = statement.executeQuery(query)) {
      List<String> values = new ArrayList<>();
      while (rows.next()) {
        values.add(rows.getString(1));
      }
      return values;
    }
  }

  private static SessionRecord newSession(Duration idleTtl, Duration absoluteTtl) {
    return SessionRecord.open(
        CallerId.of("tenant", "alice"), BrowserType.CHROME, idleTtl, absoluteTtl);
  }

  private SessionRecord register(SessionRecord session) {
    registry.acquirePermit();
    lifecycle.open(
        session,
        new SessionHandle(session.id(), DriverFactory.StartedDriver.unleased(mock(Browser.class))));
    tracker.recordCreate(session);
    return session;
  }

  // A new transaction each time, so the row comes from the database and not a cached entity.
  private static BrowserSessionEntity load(SessionRecord handle) {
    return load(handle.id());
  }

  private static BrowserSessionEntity load(UUID id) {
    return QuarkusTransaction.requiringNew().call(() -> BrowserSessionEntity.findById(id));
  }

  private static void assertClosed(BrowserSessionEntity row, Status status, ClosedReason reason) {
    assertThat(row.getStatus()).isEqualTo(status);
    assertThat(row.getClosedReason()).isEqualTo(reason);
    assertThat(row.getClosedAt()).isNotNull();
  }

  public static class Postgres implements QuarkusTestResourceLifecycleManager {

    private final PostgreSQLContainer<?> container =
        new PostgreSQLContainer<>(DockerImageName.parse("postgres:17-alpine"));

    @Override
    public Map<String, String> start() {
      container.start();
      return Map.of(
          "quarkus.datasource.jdbc.url", container.getJdbcUrl(),
          "quarkus.datasource.username", container.getUsername(),
          "quarkus.datasource.password", container.getPassword());
    }

    @Override
    public void stop() {
      container.stop();
    }
  }

  public static class PostgresProfile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      // The tests run the reaper themselves.
      // Room for the tests that hold several sessions at once.
      return Map.of(
          "quarkus.scheduler.enabled", "false",
          "browserservice.selenium.replica-capacity", "20");
    }
  }
}
