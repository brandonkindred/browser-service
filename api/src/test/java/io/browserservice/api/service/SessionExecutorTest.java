package io.browserservice.api.service;

import static io.browserservice.api.service.SessionExecutor.Policy.CAPTURE;
import static io.browserservice.api.service.SessionExecutor.Policy.INTERACTIVE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.SessionHeldElsewhereException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLookup;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.faulttolerance.api.CircuitBreakerMaintenance;
import io.smallrye.faulttolerance.api.CircuitBreakerState;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.remote.UnreachableBrowserException;

/** Exercises the CDI-managed executor so the breaker and bulkhead interceptors actually fire. */
@QuarkusTest
@TestProfile(SeleniumGuardTest.NoDbProfile.class)
class SessionExecutorTest {

  @Inject SessionStore store;

  @Test
  void sessionHeldByAnotherPodIsNotReportedAsMissing() {
    UUID id = UUID.randomUUID();
    SessionRecord record =
        SessionRecord.open(
            ALICE, BrowserType.CHROME, Duration.ofSeconds(60), Duration.ofSeconds(60));
    SessionStore shared = mock(SessionStore.class);
    when(shared.lookup(id)).thenReturn(new SessionLookup.HeldElsewhere(record, "pod-b"));

    assertThatThrownBy(() -> SessionExecutor.requireOwner(shared, id, ALICE))
        .isInstanceOf(SessionHeldElsewhereException.class);
    // Another caller learns only that it is not theirs.
    assertThatThrownBy(() -> SessionExecutor.requireOwner(shared, id, BOB))
        .isInstanceOf(SessionForbiddenException.class);
  }

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");

  /** The size of each bulkhead on {@link SeleniumGuard}. */
  private static final int SLOTS = 10;

  @Inject SessionExecutor executor;

  @Inject SessionRegistry registry;

  @Inject CircuitBreakerMaintenance maintenance;

  private final List<UUID> sessions = new ArrayList<>();

  @BeforeEach
  void resetBreaker() {
    maintenance.resetAll();
  }

  @AfterEach
  void cleanUp() {
    sessions.forEach(registry::remove);
    maintenance.resetAll();
  }

  @Test
  void passesTheSessionToTheWorkAndReturnsItsResult() {
    SessionHandle handle = register();

    assertThat(executor.<SessionHandle>run(handle.id(), ALICE, INTERACTIVE, h -> h))
        .isSameAs(handle);
    assertThat(executor.<String>run(handle.id(), ALICE, CAPTURE, h -> "shot")).isEqualTo("shot");
  }

  @Test
  void rejectsAnotherCallerBeforeRunningTheWork() {
    UUID id = register().id();
    List<String> ran = new ArrayList<>();

    assertThatThrownBy(() -> executor.runVoid(id, BOB, INTERACTIVE, h -> ran.add("x")))
        .isInstanceOf(SessionForbiddenException.class);
    assertThatThrownBy(
            () -> executor.runVoid(UUID.randomUUID(), ALICE, INTERACTIVE, h -> ran.add("x")))
        .isInstanceOf(SessionNotFoundException.class);
    assertThat(ran).isEmpty();
  }

  @Test
  void commandsQueuedOnOneSessionDoNotStarveAnother() throws Exception {
    SessionHandle busy = register();
    UUID other = register().id();
    int queued = SLOTS + 2;
    CountDownLatch running = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(queued + 1);
    try {
      List<Future<?>> flood = new ArrayList<>();
      flood.add(
          pool.submit(
              () ->
                  executor.runVoid(
                      busy.id(),
                      ALICE,
                      INTERACTIVE,
                      h -> {
                        running.countDown();
                        await(release);
                      })));
      assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();
      for (int i = 0; i < queued; i++) {
        flood.add(pool.submit(() -> executor.runVoid(busy.id(), ALICE, INTERACTIVE, h -> {})));
      }
      Instant deadline = Instant.now().plusSeconds(5);
      while (busy.binding().lock().getQueueLength() < queued && Instant.now().isBefore(deadline)) {
        Thread.sleep(10);
      }
      assertThat(busy.binding().lock().getQueueLength()).isEqualTo(queued);

      assertThat(executor.<String>run(other, ALICE, INTERACTIVE, h -> "ok")).isEqualTo("ok");

      release.countDown();
      for (Future<?> command : flood) {
        command.get(5, TimeUnit.SECONDS);
      }
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void refreshesTheIdleClockOncePerCommandBeforeTheWork() throws InterruptedException {
    SessionHandle handle = register();
    Instant before = TestSessions.record(store, handle).lastUsedAt();
    Thread.sleep(5);

    Instant during =
        executor.run(
            handle.id(),
            ALICE,
            INTERACTIVE,
            h -> {
              Instant seen = TestSessions.record(store, h).lastUsedAt();
              sleep(5);
              return seen;
            });

    assertThat(during).isAfter(before);
    assertThat(TestSessions.record(store, handle).lastUsedAt()).isEqualTo(during);
  }

  @Test
  void releasesTheLockAndTheSlotWhenTheWorkThrows() {
    SessionHandle handle = register();

    // More failures than there are slots: a leaked slot would turn these into BulkheadException.
    for (int i = 0; i <= SLOTS; i++) {
      assertThatThrownBy(
              () ->
                  executor.runVoid(
                      handle.id(),
                      ALICE,
                      INTERACTIVE,
                      h -> {
                        throw new IllegalStateException("boom");
                      }))
          .isInstanceOf(IllegalStateException.class);
      assertThat(handle.binding().lock().isLocked()).isFalse();
    }
    assertThat(executor.<String>run(handle.id(), ALICE, INTERACTIVE, h -> "ok")).isEqualTo("ok");
  }

  @Test
  void eachPolicyHasItsOwnBreaker() {
    UUID id = register().id();

    for (int i = 0; i < 25; i++) {
      assertThatThrownBy(
              () ->
                  executor.runVoid(
                      id,
                      ALICE,
                      CAPTURE,
                      h -> {
                        throw new UnreachableBrowserException("gone");
                      }))
          .isInstanceOfAny(UnreachableBrowserException.class, CircuitBreakerOpenException.class);
    }

    assertThat(maintenance.currentState("selenium-capture")).isEqualTo(CircuitBreakerState.OPEN);
    assertThat(executor.<String>run(id, ALICE, INTERACTIVE, h -> "ok")).isEqualTo("ok");
  }

  private SessionHandle register() {
    SessionHandle handle =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            ALICE,
            BrowserType.CHROME,
            Duration.ofMinutes(5),
            Duration.ofMinutes(30));
    registry.acquirePermit();
    registry.register(handle);
    sessions.add(handle.id());
    return handle;
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("never released");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
