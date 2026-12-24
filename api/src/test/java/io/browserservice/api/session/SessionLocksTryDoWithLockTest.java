package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SessionLocksTryDoWithLockTest {

  private final SessionStore store = new InMemorySessionStore();

  private SessionLocks locks;
  private SessionHandle handle;

  @BeforeEach
  void setUp() {
    locks =
        new SessionLocks(
            new EngineProperties(
                new EngineProperties.SessionProps(10, 60, 5, 5000),
                new EngineProperties.SeleniumProps("", 0, 0, 0, false, 0),
                new EngineProperties.AppiumProps("", "", "", 0, 0, 0),
                new EngineProperties.BrowserStackProps(
                    false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000,
                    180000),
                new EngineProperties.WebSocketProps(
                    32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
                new EngineProperties.SecurityProps(java.util.List.of())),
            store);
    handle =
        TestSessions.desktop(
            store,
            Mockito.mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
  }

  @Test
  void doesNotRefreshIdleTtl() throws InterruptedException {
    Instant before = TestSessions.record(store, handle).lastUsedAt();
    Thread.sleep(10);

    Optional<String> result = locks.tryDoWithLock(handle, h -> "ok");

    assertThat(result).contains("ok");
    assertThat(TestSessions.record(store, handle).lastUsedAt())
        .as("watcher path must NOT bump lastUsedAt")
        .isEqualTo(before);
  }

  @Test
  void returnsEmptyOnContention() throws InterruptedException {
    Thread holder =
        new Thread(
            () -> {
              handle.binding().lock().lock();
              try {
                Thread.sleep(200);
              } catch (InterruptedException ignored) {
              } finally {
                handle.binding().lock().unlock();
              }
            });
    holder.setDaemon(true);
    holder.start();
    Thread.sleep(20);

    Optional<String> result = locks.tryDoWithLock(handle, h -> "ok");

    assertThat(result).isEmpty();
    holder.join(500);
  }

  @Test
  void emptyOnNullWorkResult() {
    Optional<String> result = locks.tryDoWithLock(handle, h -> null);
    assertThat(result).isEmpty();
  }

  @Test
  void skipsWhenLockHeldByCallingThread() {
    handle.binding().lock().lock();
    try {
      assertThat(locks.tryDoWithLock(handle, h -> "ok")).isEmpty();
      assertThat(handle.binding().lock().getHoldCount()).isEqualTo(1);
    } finally {
      handle.binding().lock().unlock();
    }
  }

  @Test
  void skipsWithoutBargingWhenLockIsFreeButHasQueuedWaiters() {
    ReentrantLock lock = mock(ReentrantLock.class);
    when(lock.hasQueuedThreads()).thenReturn(true);
    AtomicBoolean ran = new AtomicBoolean();

    Optional<Boolean> result = locks.tryDoWithLock(handleWith(lock), h -> ran.getAndSet(true));

    assertThat(result).isEmpty();
    assertThat(ran).isFalse();
    verify(lock, never()).tryLock();
  }

  @Test
  void backsOffWhenWaiterQueuesDuringAcquisition() {
    ReentrantLock lock = mock(ReentrantLock.class);
    when(lock.hasQueuedThreads()).thenReturn(false, true);
    when(lock.tryLock()).thenReturn(true);
    AtomicBoolean ran = new AtomicBoolean();

    Optional<Boolean> result = locks.tryDoWithLock(handleWith(lock), h -> ran.getAndSet(true));

    assertThat(result).isEmpty();
    assertThat(ran).isFalse();
    verify(lock).unlock();
  }

  @Test
  void queuedCommandRunsBeforeAnyWatcher() throws InterruptedException {
    List<String> order = new CopyOnWriteArrayList<>();
    AtomicBoolean stop = new AtomicBoolean();
    Thread command =
        new Thread(() -> locks.doWithLockVoid(handle, h -> order.add("command")), "command");
    List<Thread> watchers = new ArrayList<>();
    handle.binding().lock().lock();
    try {
      command.start();
      await(() -> handle.binding().lock().hasQueuedThread(command));
      watchers = startWatcherLoad(stop, () -> order.add("watcher"));
    } finally {
      handle.binding().lock().unlock();
    }
    try {
      command.join(5_000);
      await(() -> order.contains("watcher"));
    } finally {
      stopAndJoin(stop, watchers);
    }

    assertThat(order).first().isEqualTo("command");
  }

  @Test
  void commandsAreNotStarvedUnderWatcherLoad() {
    AtomicBoolean stop = new AtomicBoolean();
    AtomicInteger watcherRuns = new AtomicInteger();
    List<Thread> watchers = startWatcherLoad(stop, watcherRuns::incrementAndGet);
    int completed = 0;
    try {
      await(() -> watcherRuns.get() > 0);
      for (int i = 0; i < 200; i++) {
        // Throws SessionBusyException if the command cannot get the lock in time.
        completed += locks.doWithLock(handle, h -> 1);
      }
    } finally {
      stopAndJoin(stop, watchers);
    }

    assertThat(completed).isEqualTo(200);
  }

  private List<Thread> startWatcherLoad(AtomicBoolean stop, Runnable onRun) {
    List<Thread> threads = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      Thread thread =
          new Thread(
              () -> {
                while (!stop.get()) {
                  locks.tryDoWithLock(
                      handle,
                      h -> {
                        onRun.run();
                        return null;
                      });
                  Thread.onSpinWait();
                }
              });
      thread.setDaemon(true);
      thread.start();
      threads.add(thread);
    }
    return threads;
  }

  private static void stopAndJoin(AtomicBoolean stop, List<Thread> threads) {
    stop.set(true);
    for (Thread thread : threads) {
      try {
        thread.join(5_000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private static void await(BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("timed out waiting for condition").isLessThan(deadline);
      Thread.onSpinWait();
    }
  }

  private static SessionHandle handleWith(ReentrantLock lock) {
    SessionHandle mocked = mock(SessionHandle.class);
    DriverBinding binding = mock(DriverBinding.class);
    when(mocked.binding()).thenReturn(binding);
    when(binding.lock()).thenReturn(lock);
    return mocked;
  }
}
