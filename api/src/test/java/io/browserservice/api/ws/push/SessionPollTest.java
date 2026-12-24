package io.browserservice.api.ws.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SessionPollTest {

  private final SessionStore store = new InMemorySessionStore();

  private final List<String> ticks = new ArrayList<>();
  private final Set<UUID> polling = new HashSet<>();
  private ScheduledExecutorService scheduler;
  private ThreadPoolExecutor workers;
  private Runnable pending;
  private long pendingDelay;
  private long now;
  private boolean alive = true;
  private int goneCalls;

  @BeforeEach
  void setUp() {
    scheduler = mock(ScheduledExecutorService.class);
    // Runs each dispatched poll inline, so a timer firing is one synchronous run.
    workers = mock(ThreadPoolExecutor.class);
    doAnswer(
            inv -> {
              inv.<Runnable>getArgument(0).run();
              return null;
            })
        .when(workers)
        .execute(any(Runnable.class));
    doAnswer(
            inv -> {
              assertThat(pending).as("only one run may be pending").isNull();
              pending = inv.getArgument(0);
              pendingDelay = inv.getArgument(1);
              return mock(ScheduledFuture.class);
            })
        .when(scheduler)
        .schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
  }

  @Test
  void eachWatcherRunsAtItsOwnPeriod() {
    poll(watcher("a", 250), watcher("b", 1000), watcher("c", 600)).start();

    runUntil(2000);

    assertThat(ticks)
        .containsExactly(
            "a@250", "a@500", "c@600", "a@750", "a@1000", "b@1000", "c@1200", "a@1250", "a@1500",
            "a@1750", "c@1800", "a@2000", "b@2000");
  }

  @Test
  void throwingWatcherDoesNotStarveTheOthersOrStopThePoll() {
    Runnable boom =
        () -> {
          throw new AssertionError("boom");
        };
    poll(watcher("a", 100, boom), watcher("b", 100)).start();

    runUntil(200);

    assertThat(ticks).containsExactly("a@100", "b@100", "a@200", "b@200");
  }

  @Test
  void missedSlotsAreDroppedInsteadOfReplayed() {
    Runnable slowOnce =
        () -> {
          if (ticks.size() == 1) {
            now += TimeUnit.MILLISECONDS.toNanos(350);
          }
        };
    poll(watcher("a", 100, slowOnce), watcher("b", 200)).start();

    runUntil(600);

    // a's first tick lasts until 450: b (due at 200) runs right after, then both rejoin their grid.
    assertThat(ticks).containsExactly("a@100", "b@450", "a@500", "a@600", "b@600");
  }

  @Test
  void cancelMidRunStopsTheRemainingWatchers() {
    SessionPoll[] poll = new SessionPoll[1];
    poll[0] = poll(watcher("a", 100, () -> poll[0].cancel()), watcher("b", 100));
    poll[0].start();

    runUntil(500);

    assertThat(ticks).containsExactly("a@100");
    assertThat(pending).isNull();
  }

  @Test
  void removedSessionStopsThePollBeforeAnyFurtherTick() {
    poll(watcher("a", 100, () -> alive = false), watcher("b", 100)).start();

    pendingDelay = TimeUnit.MILLISECONDS.toNanos(100);
    runNext();

    assertThat(ticks).containsExactly("a@100");
    assertThat(goneCalls).isEqualTo(1);
  }

  @Test
  void pollDropsItsSlotsWhileAnEarlierPollOfTheSessionIsStillRunning() {
    UUID sessionId = UUID.randomUUID();
    polling.add(sessionId);
    poll(sessionId, watcher("a", 100)).start();

    runUntil(250);
    assertThat(ticks).isEmpty();
    assertThat(polling).containsExactly(sessionId);

    polling.clear();
    runUntil(300);
    assertThat(ticks).containsExactly("a@300");
    assertThat(polling).isEmpty();
  }

  @Test
  void timerAlreadyFiringWhenCancelledDoesNotReachThePool() {
    SessionPoll poll = poll(watcher("a", 100));
    poll.start();

    poll.cancel();
    runUntil(500);

    verify(workers).remove(poll);
    verify(workers, never()).execute(any(Runnable.class));
    assertThat(ticks).isEmpty();
  }

  @Test
  void shutDownPoolEndsThePollQuietly() {
    doThrow(new RejectedExecutionException()).when(workers).execute(any(Runnable.class));
    poll(watcher("a", 100)).start();

    runUntil(500);

    assertThat(ticks).isEmpty();
    assertThat(pending).isNull();
  }

  @Test
  void commandQueuedDuringOneWatcherGetsTheLockBeforeTheNext() throws Exception {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(10, 60, 5, 5000), null, null, null, null, null);
    SessionLocks locks = new SessionLocks(props, store);
    SessionHandle handle =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    List<String> order = java.util.Collections.synchronizedList(new ArrayList<>());
    Thread command =
        new Thread(() -> locks.doWithLockVoid(handle, h -> order.add("command")), "command");

    SessionEventWatcher first =
        lockingWatcher(
            locks,
            handle,
            () -> {
              order.add("first");
              command.start();
              while (!handle.binding().lock().hasQueuedThread(command)) {
                Thread.onSpinWait();
              }
            });
    SessionEventWatcher second =
        lockingWatcher(
            locks,
            handle,
            () -> {
              order.add("second");
            });
    poll(first, second).start();

    pendingDelay = TimeUnit.MILLISECONDS.toNanos(100);
    runNext();
    command.join(5000);

    // The second watcher either skipped or ran after the command, never ahead of it.
    assertThat(order).startsWith("first", "command");
  }

  private SessionPoll poll(SessionEventWatcher... watchers) {
    return poll(UUID.randomUUID(), watchers);
  }

  private SessionPoll poll(UUID sessionId, SessionEventWatcher... watchers) {
    return new SessionPoll(
        sessionId,
        List.of(watchers),
        scheduler,
        workers,
        polling,
        () -> alive,
        () -> goneCalls++,
        () -> now);
  }

  private void runUntil(long endMs) {
    long end = TimeUnit.MILLISECONDS.toNanos(endMs);
    while (pending != null && now + pendingDelay <= end) {
      runNext();
    }
  }

  private void runNext() {
    Runnable run = pending;
    pending = null;
    now += pendingDelay;
    run.run();
  }

  private SessionEventWatcher watcher(String name, int periodMs) {
    return watcher(name, periodMs, () -> {});
  }

  private SessionEventWatcher watcher(String name, int periodMs, Runnable body) {
    return new SessionEventWatcher() {
      @Override
      public int periodMs() {
        return periodMs;
      }

      @Override
      public void tick() {
        ticks.add(name + "@" + TimeUnit.NANOSECONDS.toMillis(now));
        body.run();
      }
    };
  }

  private static SessionEventWatcher lockingWatcher(
      SessionLocks locks, SessionHandle handle, Runnable body) {
    return new SessionEventWatcher() {
      @Override
      public int periodMs() {
        return 100;
      }

      @Override
      public void tick() {
        locks.tryDoWithLock(
            handle,
            h -> {
              body.run();
              return null;
            });
      }
    };
  }
}
