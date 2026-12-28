package io.browserservice.api.ws.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.ws.SerialExecutor;
import io.browserservice.api.ws.WsConnectionState;
import io.browserservice.api.ws.WsSessionConnections;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.NoAlertPresentException;
import org.openqa.selenium.WebDriver;

class WatcherCoordinatorTest {

  private final SessionStore store = new InMemorySessionStore();

  private SessionRegistry registry;
  private SessionLocks locks;
  private WsSessionConnections connections;
  private EventBroadcaster broadcaster;
  private ScheduledExecutorService scheduler;
  private ThreadPoolExecutor workers;
  private WatcherCoordinator coordinator;

  private SessionHandle handle;
  private UUID sessionId;

  @BeforeEach
  void setUp() {
    EngineProperties props = props();
    registry = TestSessions.registry(props);
    locks = new SessionLocks(props, store);
    connections = new WsSessionConnections();
    broadcaster = mock(EventBroadcaster.class);
    scheduler =
        Executors.newScheduledThreadPool(
            1,
            r -> {
              Thread t = new Thread(r, "test-ws-scheduler");
              t.setDaemon(true);
              return t;
            });
    workers =
        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>());
    coordinator =
        new WatcherCoordinator(
            connections, registry, locks, broadcaster, scheduler, workers, props);

    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.switchTo().alert()).thenThrow(new NoAlertPresentException("no"));
    handle =
        TestSessions.desktop(
            store,
            browser,
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    sessionId = handle.id();
    registry.acquirePermit();
    registry.register(handle);
  }

  @AfterEach
  void tearDown() {
    scheduler.shutdownNow();
    workers.shutdownNow();
  }

  @Test
  void firstAttachStartsWatchersAndLastDetachStopsThem() {
    WsConnectionState a = newConnection("alice-1");
    WsConnectionState b = newConnection("alice-2");

    coordinator.onSessionAttached(sessionId, a);
    assertThat(coordinator.isWatching(sessionId)).isTrue();

    coordinator.onSessionAttached(sessionId, b);
    assertThat(coordinator.isWatching(sessionId)).isTrue();

    coordinator.onSessionDetached(sessionId, a);
    // Still has b bound — must keep watching.
    assertThat(coordinator.isWatching(sessionId)).isTrue();

    coordinator.onSessionDetached(sessionId, b);
    assertThat(coordinator.isWatching(sessionId)).isFalse();
    assertThat(coordinator.sessionLockCount()).isZero();
  }

  @Test
  void detachWithoutPriorAttachIsHarmless() {
    WsConnectionState a = newConnection("alice-1");
    coordinator.onSessionDetached(sessionId, a);
    assertThat(coordinator.isWatching(sessionId)).isFalse();
    assertThat(coordinator.sessionLockCount()).isZero();
  }

  @Test
  void rapidAttachDetachInterleavingsConvergeCleanly() throws Exception {
    int rounds = 200;
    WsConnectionState a = newConnection("alice-1");
    WsConnectionState b = newConnection("alice-2");

    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newFixedThreadPool(2);
    java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
    pool.submit(
        () -> {
          try {
            start.await();
          } catch (InterruptedException ignored) {
          }
          for (int i = 0; i < rounds; i++) {
            coordinator.onSessionAttached(sessionId, a);
            coordinator.onSessionDetached(sessionId, a);
          }
        });
    pool.submit(
        () -> {
          try {
            start.await();
          } catch (InterruptedException ignored) {
          }
          for (int i = 0; i < rounds; i++) {
            coordinator.onSessionAttached(sessionId, b);
            coordinator.onSessionDetached(sessionId, b);
          }
        });
    start.countDown();
    pool.shutdown();
    assertThat(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

    assertThat(connections.isTracked(sessionId)).isFalse();
    assertThat(coordinator.isWatching(sessionId)).isFalse();
  }

  @Test
  void concurrentFirstAttachAndLastDetachKeepBoundConnectionsWatched() throws Exception {
    int threads = 4;
    int rounds = 2_000;
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CyclicBarrier start = new CyclicBarrier(threads);
    List<Future<?>> results = new ArrayList<>();
    try {
      for (int t = 0; t < threads; t++) {
        WsConnectionState conn = newConnection("alice-" + t);
        results.add(
            pool.submit(
                () -> {
                  start.await();
                  for (int i = 0; i < rounds; i++) {
                    coordinator.onSessionAttached(sessionId, conn);
                    assertThat(coordinator.isWatching(sessionId)).isTrue();
                    coordinator.onSessionDetached(sessionId, conn);
                  }
                  return null;
                }));
      }
      for (Future<?> result : results) {
        result.get(30, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(coordinator.isWatching(sessionId)).isFalse();
    assertThat(coordinator.sessionLockCount()).isZero();
  }

  @Test
  void attachToVanishedSessionIsCleanedUp() {
    WsConnectionState a = newConnection("alice-1");
    registry.remove(sessionId);

    coordinator.onSessionAttached(sessionId, a);

    assertThat(coordinator.isWatching(sessionId)).isFalse();
    assertThat(connections.isTracked(sessionId)).isFalse();
    assertThat(coordinator.sessionLockCount()).isZero();
  }

  @Test
  void eachWatchedSessionSchedulesExactlyOneTaskAndCancelsItOnLastDetach() {
    ScheduledExecutorService mockScheduler = mock(ScheduledExecutorService.class);
    ScheduledFuture<?> future = mock(ScheduledFuture.class);
    doReturn(future).when(mockScheduler).schedule(any(Runnable.class), anyLong(), any());
    coordinator =
        new WatcherCoordinator(
            connections, registry, locks, broadcaster, mockScheduler, workers, props());
    WsConnectionState a = newConnection("alice-1");
    WsConnectionState b = newConnection("alice-2");

    coordinator.onSessionAttached(sessionId, a);
    coordinator.onSessionAttached(sessionId, b);

    verify(mockScheduler).schedule(any(Runnable.class), anyLong(), any());
    verifyNoMoreInteractions(mockScheduler);

    coordinator.onSessionDetached(sessionId, a);
    verify(future, never()).cancel(false);
    coordinator.onSessionDetached(sessionId, b);
    verify(future).cancel(false);
  }

  @Test
  void pollStopsWatchingOnceTheSessionIsRemoved() throws Exception {
    coordinator.onSessionAttached(sessionId, newConnection("alice-1"));
    registry.remove(sessionId);

    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (coordinator.isWatching(sessionId) && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }

    assertThat(coordinator.isWatching(sessionId)).isFalse();
  }

  @Test
  void saturatedPoolHoldsOneRunPerSessionAndDropsItOnDetach() throws Exception {
    CountDownLatch blocked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    workers.execute(
        () -> {
          blocked.countDown();
          try {
            release.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    assertThat(blocked.await(5, TimeUnit.SECONDS)).isTrue();
    WsConnectionState a = newConnection("alice-1");

    coordinator.onSessionAttached(sessionId, a);
    awaitQueued(1);
    // Several more alert periods pass without piling up further runs.
    Thread.sleep(700);
    assertThat(workers.getQueue()).hasSize(1);

    coordinator.onSessionDetached(sessionId, a);
    assertThat(workers.getQueue()).isEmpty();

    coordinator.onSessionAttached(sessionId, a);
    awaitQueued(1);
    registry.remove(sessionId);
    release.countDown();

    // The queued run happens once a worker is free, and sees the session is gone.
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (coordinator.isWatching(sessionId) && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(coordinator.isWatching(sessionId)).isFalse();
  }

  private void awaitQueued(int size) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (workers.getQueue().size() < size && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(workers.getQueue()).hasSize(size);
  }

  private static WsConnectionState newConnection(String id) {
    return new WsConnectionState(
        CallerId.of("test-tenant", "alice"),
        id,
        "ws-" + id,
        new SerialExecutor(Runnable::run),
        new Semaphore(8));
  }

  private static EngineProperties props() {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, 5, 5000),
        new EngineProperties.SeleniumProps("", 0, 0, 0, false, 0),
        new EngineProperties.AppiumProps("", "", "", 0, 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
