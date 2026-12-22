package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class SerialExecutorTest {

  private ExecutorService pool;

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
  }

  @Test
  void runsInSubmissionOrderWithoutOverlap() throws Exception {
    pool = Executors.newFixedThreadPool(8);
    SerialExecutor serial = new SerialExecutor(pool);
    List<Integer> seen = new CopyOnWriteArrayList<>();
    AtomicInteger running = new AtomicInteger();
    AtomicBoolean overlapped = new AtomicBoolean();
    CountDownLatch done = new CountDownLatch(500);

    for (int i = 0; i < 500; i++) {
      int n = i;
      serial.execute(
          () -> {
            if (running.incrementAndGet() != 1) {
              overlapped.set(true);
            }
            seen.add(n);
            Thread.yield();
            running.decrementAndGet();
            done.countDown();
          });
    }

    assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(seen).containsExactlyElementsOf(IntStream.range(0, 500).boxed().toList());
    assertThat(overlapped).isFalse();
  }

  @Test
  void slowConnectionDoesNotBlockOthers() throws Exception {
    pool = Executors.newFixedThreadPool(2);
    SerialExecutor slow = new SerialExecutor(pool);
    SerialExecutor other = new SerialExecutor(pool);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(1);

    slow.execute(() -> await(release));
    slow.execute(() -> await(release));
    other.execute(done::countDown);

    assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
    release.countDown();
  }

  @Test
  void backloggedConnectionYieldsTheWorkerBetweenTasks() throws Exception {
    pool = Executors.newSingleThreadExecutor();
    SerialExecutor busy = new SerialExecutor(pool);
    SerialExecutor other = new SerialExecutor(pool);
    List<String> order = new CopyOnWriteArrayList<>();
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(3);

    busy.execute(
        () -> {
          await(release);
          order.add("busy-1");
          done.countDown();
        });
    busy.execute(
        () -> {
          order.add("busy-2");
          done.countDown();
        });
    other.execute(
        () -> {
          order.add("other");
          done.countDown();
        });
    release.countDown();

    assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(order).containsExactly("busy-1", "other", "busy-2");
  }

  @Test
  void shutdownNowDropsQueuedTasksAndInterruptsTheRunningOne() throws Exception {
    pool = Executors.newSingleThreadExecutor();
    SerialExecutor serial = new SerialExecutor(pool);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    AtomicBoolean queuedRan = new AtomicBoolean();

    serial.execute(
        () -> {
          started.countDown();
          try {
            Thread.sleep(30_000);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            interrupted.countDown();
          }
        });
    serial.execute(() -> queuedRan.set(true));
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
    serial.shutdownNow();

    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    // Drain the single worker so anything wrongly left queued would have run by now.
    pool.submit(() -> {}).get(5, TimeUnit.SECONDS);
    assertThat(queuedRan).isFalse();
    assertThatThrownBy(() -> serial.execute(() -> {}))
        .isInstanceOf(RejectedExecutionException.class);
  }

  @Test
  void interruptFlagAndMdcDoNotLeakIntoTheNextTask() throws Exception {
    pool = Executors.newSingleThreadExecutor();
    // Run steps inline on one worker so the pool cannot reset the flag between them.
    List<Runnable> steps = new ArrayList<>();
    SerialExecutor serial = new SerialExecutor(steps::add);
    AtomicBoolean leaked = new AtomicBoolean();

    serial.execute(
        () -> {
          MDC.put("requestId", "r-1");
          Thread.currentThread().interrupt();
        });
    serial.execute(
        () -> leaked.set(Thread.currentThread().isInterrupted() || MDC.get("requestId") != null));
    pool.submit(
            () -> {
              for (int i = 0; i < steps.size(); i++) {
                steps.get(i).run();
              }
            })
        .get(5, TimeUnit.SECONDS);

    assertThat(steps).hasSize(2);
    assertThat(leaked).isFalse();
  }

  @Test
  void keepsDrainingAfterTaskThrows() throws Exception {
    pool = Executors.newSingleThreadExecutor();
    SerialExecutor serial = new SerialExecutor(pool);
    CountDownLatch done = new CountDownLatch(1);

    serial.execute(
        () -> {
          throw new IllegalStateException("boom");
        });
    serial.execute(done::countDown);

    assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void poolRejectionSurfacesToTheSubmitter() {
    pool = Executors.newSingleThreadExecutor();
    pool.shutdown();
    SerialExecutor serial = new SerialExecutor(pool);

    assertThatThrownBy(() -> serial.execute(() -> {}))
        .isInstanceOf(RejectedExecutionException.class);
    // Not left marked as scheduled: a later submit asks the pool again instead of queueing forever.
    assertThatThrownBy(() -> serial.execute(() -> {}))
        .isInstanceOf(RejectedExecutionException.class);
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
