package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.looksee.browser.enums.BrowserType;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What every {@link SessionStore} must do. An implementation's test extends this and supplies a
 * backend; nothing here depends on how records are kept, or on getting the same instance back.
 * Times are whole milliseconds, the finest precision asked of a store.
 */
public abstract class SessionStoreContractTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");
  private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");
  private static final Duration IDLE = Duration.ofSeconds(10);
  private static final Duration ABSOLUTE = Duration.ofSeconds(60);
  private static final int ROUNDS = 100;

  private SessionStore store;
  private SessionStore otherPod;

  /**
   * An empty shared backend, as a function from a pod id to the store that pod sees. Called once
   * per test.
   */
  protected abstract Function<String, SessionStore> newBackend();

  @BeforeEach
  void createStores() {
    Function<String, SessionStore> backend = newBackend();
    store = backend.apply("pod-a");
    otherPod = backend.apply("pod-b");
  }

  private static SessionRecord session(CallerId owner) {
    return new SessionRecord(
        UUID.randomUUID(),
        owner,
        new SessionTarget.Engine(BrowserType.CHROME),
        CREATED,
        CREATED,
        IDLE,
        ABSOLUTE,
        null);
  }

  private SessionRecord inserted() {
    SessionRecord session = session(ALICE);
    store.insert(session);
    return session;
  }

  @Test
  void namesItsPod() {
    assertThat(store.podId()).isEqualTo("pod-a");
    assertThat(otherPod.podId()).isEqualTo("pod-b");
  }

  @Test
  void returnsWhatWasInserted() {
    SessionRecord session = inserted();

    assertThat(store.lookup(session.id())).isEqualTo(new SessionLookup.Held(session));
    assertThat(store.listHeld()).containsExactly(session);
  }

  @Test
  void refusesToReplaceSession() {
    SessionRecord session = inserted();

    assertThatThrownBy(() -> store.insert(session)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> otherPod.insert(session)).isInstanceOf(IllegalStateException.class);
    assertThat(store.listHeld()).containsExactly(session);
  }

  @Test
  void tellsUnknownSessionFromOneHeldByAnotherPod() {
    SessionRecord session = inserted();

    assertThat(otherPod.lookup(session.id()))
        .isEqualTo(new SessionLookup.HeldElsewhere(session, "pod-a"));
    assertThat(otherPod.lookup(UUID.randomUUID())).isEqualTo(new SessionLookup.Missing());
    assertThat(otherPod.listHeld()).isEmpty();
  }

  @Test
  void listsOwnersSessionsOnEveryPod() {
    SessionRecord here = inserted();
    SessionRecord there = session(ALICE);
    otherPod.insert(there);
    store.insert(session(BOB));

    assertThat(store.listByOwner(ALICE)).containsExactlyInAnyOrder(here, there);
    assertThat(store.listByOwner(CallerId.of("other-tenant", "alice"))).isEmpty();
  }

  @Test
  void touchOnlyMovesTheIdleClockForward() {
    SessionRecord session = inserted();
    Instant later = CREATED.plusSeconds(5);

    assertThat(store.touch(session.id(), later))
        .hasValueSatisfying(s -> assertThat(s.lastUsedAt()).isEqualTo(later));
    assertThat(store.touch(session.id(), CREATED.plusSeconds(2)))
        .hasValueSatisfying(s -> assertThat(s.lastUsedAt()).isEqualTo(later));
    assertThat(store.lookup(session.id()).found())
        .hasValueSatisfying(s -> assertThat(s.lastUsedAt()).isEqualTo(later));
    assertThat(session.lastUsedAt()).isEqualTo(CREATED);
  }

  @Test
  void touchAndAuditUrlKeepEachOthersChanges() {
    SessionRecord session = inserted();

    store.setAuditUrl(session.id(), "https://example.com/?token=secret");
    store.touch(session.id(), CREATED.plusSeconds(5));

    assertThat(store.lookup(session.id()).found())
        .hasValueSatisfying(
            s -> {
              assertThat(s.auditUrl()).isEqualTo("https://example.com/?token=secret");
              assertThat(s.lastUsedAt()).isEqualTo(CREATED.plusSeconds(5));
              assertThat(s.toString()).doesNotContain("secret");
            });
  }

  @Test
  void onlyTheHoldingPodChangesSession() {
    SessionRecord session = inserted();

    assertThat(otherPod.touch(session.id(), CREATED.plusSeconds(5))).isEmpty();
    assertThat(otherPod.setAuditUrl(session.id(), "https://example.com/")).isEmpty();
    assertThat(otherPod.closeIfExpired(session.id(), CREATED.plusSeconds(120), false)).isEmpty();
    assertThat(otherPod.close(session.id())).isEmpty();

    assertThat(store.lookup(session.id())).isEqualTo(new SessionLookup.Held(session));
  }

  @Test
  void closeReturnsTheFinalRecordOnce() {
    SessionRecord session = inserted();
    store.setAuditUrl(session.id(), "https://example.com/");

    assertThat(store.close(session.id()))
        .hasValueSatisfying(s -> assertThat(s.auditUrl()).isEqualTo("https://example.com/"));
    assertThat(store.close(session.id())).isEmpty();
  }

  @Test
  void closedSessionStaysGone() {
    SessionRecord session = inserted();
    store.close(session.id());

    assertThat(store.touch(session.id(), CREATED.plusSeconds(5))).isEmpty();
    assertThat(store.setAuditUrl(session.id(), "https://example.com/")).isEmpty();
    assertThat(store.closeIfExpired(session.id(), CREATED.plusSeconds(120), false)).isEmpty();
    assertThat(store.lookup(session.id())).isEqualTo(new SessionLookup.Missing());
    assertThat(otherPod.lookup(session.id())).isEqualTo(new SessionLookup.Missing());
    assertThat(store.listHeld()).isEmpty();
    assertThat(store.listByOwner(ALICE)).isEmpty();
  }

  @Test
  void closeIfExpiredKeepsSessionUntilDeadlinePasses() {
    SessionRecord session = inserted();
    Instant idleDeadline = CREATED.plus(IDLE);

    assertThat(store.closeIfExpired(session.id(), idleDeadline, false)).isEmpty();
    store.touch(session.id(), idleDeadline);
    assertThat(store.closeIfExpired(session.id(), idleDeadline.plusSeconds(1), false)).isEmpty();
    assertThat(
            store.closeIfExpired(
                session.id(), idleDeadline.plus(IDLE).plus(1, ChronoUnit.MILLIS), false))
        .isPresent();
  }

  @Test
  void touchDoesNotExtendTheAbsoluteDeadline() {
    SessionRecord session = inserted();
    store.touch(session.id(), CREATED.plus(ABSOLUTE));

    assertThat(store.closeIfExpired(session.id(), CREATED.plus(ABSOLUTE).plusSeconds(1), false))
        .isPresent();
  }

  @Test
  void concurrentClosesHaveOneWinner() throws Exception {
    for (int round = 0; round < ROUNDS; round++) {
      UUID id = inserted().id();
      Instant expired = CREATED.plusSeconds(120);
      Callable<Optional<SessionRecord>> close = () -> store.close(id);
      Callable<Optional<SessionRecord>> expire = () -> store.closeIfExpired(id, expired, false);

      assertThat(race(List.of(close, expire, close, expire)))
          .filteredOn(Optional::isPresent)
          .hasSize(1);
    }
  }

  @Test
  void touchRacingExpiryEitherKeepsTheSessionOrFindsItGone() throws Exception {
    for (int round = 0; round < ROUNDS; round++) {
      UUID id = inserted().id();
      Instant now = CREATED.plus(IDLE).plusSeconds(1);

      List<Optional<SessionRecord>> results =
          race(List.of(() -> store.touch(id, now), () -> store.closeIfExpired(id, now, false)));

      boolean kept = store.lookup(id).found().isPresent();
      assertThat(results.get(0).isPresent()).isEqualTo(kept);
      assertThat(results.get(1).isPresent()).isNotEqualTo(kept);
    }
  }

  @Test
  void touchRacingCloseNeverRevivesTheSession() throws Exception {
    for (int round = 0; round < ROUNDS; round++) {
      UUID id = inserted().id();

      race(
          List.of(
              () -> store.touch(id, CREATED.plusSeconds(5)),
              () -> store.close(id),
              () -> store.setAuditUrl(id, "https://example.com/")));

      assertThat(store.lookup(id)).isEqualTo(new SessionLookup.Missing());
    }
  }

  private SessionRecord insertedAgedNow() {
    Instant created = Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(ABSOLUTE.multipliedBy(2));
    SessionRecord session =
        new SessionRecord(
            UUID.randomUUID(),
            ALICE,
            new SessionTarget.Engine(BrowserType.CHROME),
            created,
            created,
            IDLE,
            ABSOLUTE,
            null);
    store.insert(session);
    return session;
  }

  @Test
  void expiredSessionIsRememberedOnEveryPod() {
    SessionRecord session = insertedAgedNow();
    Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    store.closeIfExpired(session.id(), now, false);

    // Both deadlines have passed; the idle one came first.
    SessionLookup expired = new SessionLookup.Expired(ALICE, SessionRecord.ExpiryReason.IDLE, now);
    assertThat(store.lookup(session.id())).isEqualTo(expired);
    assertThat(otherPod.lookup(session.id())).isEqualTo(expired);
    assertThat(store.lookup(session.id()).found()).isEmpty();
    assertThat(store.listHeld()).isEmpty();
    assertThat(store.listByOwner(ALICE)).isEmpty();
    assertThat(store.touch(session.id(), now)).isEmpty();
    assertThat(store.close(session.id())).isEmpty();
    assertThat(store.lookup(session.id())).isEqualTo(expired);
  }

  @Test
  void sessionExpiredDuringCommandEndedAtTheAbsoluteLimit() {
    SessionRecord session = insertedAgedNow();
    Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    store.closeIfExpired(session.id(), now, true);

    assertThat(store.lookup(session.id()))
        .isEqualTo(new SessionLookup.Expired(ALICE, SessionRecord.ExpiryReason.ABSOLUTE, now));
  }

  @Test
  void sessionClosedByItsClientIsNotRememberedAsExpired() {
    SessionRecord session = insertedAgedNow();

    store.close(session.id());
    store.closeIfExpired(session.id(), Instant.now(), false);

    assertThat(store.lookup(session.id())).isEqualTo(new SessionLookup.Missing());
  }

  private static <T> List<T> race(List<Callable<T>> calls)
      throws InterruptedException, ExecutionException {
    CyclicBarrier start = new CyclicBarrier(calls.size());
    try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
      List<Callable<T>> gated = new ArrayList<>();
      for (Callable<T> call : calls) {
        gated.add(
            () -> {
              start.await();
              return call.call();
            });
      }
      List<T> results = new ArrayList<>();
      for (Future<T> result : pool.invokeAll(gated)) {
        results.add(result.get());
      }
      return results;
    }
  }
}
