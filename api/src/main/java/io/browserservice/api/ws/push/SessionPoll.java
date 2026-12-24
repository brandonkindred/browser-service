package io.browserservice.api.ws.push;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The single task that drives all of one session's watchers. The shared scheduler only times it:
 * when the earliest watcher is due, the scheduler hands this task to the watcher pool, because a
 * tick blocks on WebDriver. Each run ticks the watchers that are due, one after another, then sets
 * the timer for the next due time, so a poll is in only one place at once: waiting on the timer,
 * queued for a worker, or running. The pool's queue therefore holds at most one entry per watched
 * session.
 *
 * <p>A detach followed by a new attach creates a second poll while the first may still be blocked
 * in a tick. {@code polling} holds the sessions with a run in progress; a run that finds its
 * session there drops its due slots.
 *
 * <p>Each watcher takes (or skips) the session lock on its own, so the lock is free between
 * watchers and a user command queued during one tick goes ahead of the next. A watcher that skips
 * or throws does not affect the others. Due times stay on each watcher's own period grid; slots
 * missed because a run took too long are dropped rather than replayed.
 */
final class SessionPoll implements Runnable {

  private static final Logger log = LoggerFactory.getLogger(SessionPoll.class);
  private static final int MIN_PERIOD_MS = 50;

  private final UUID sessionId;
  private final List<SessionEventWatcher> watchers;
  private final ScheduledExecutorService scheduler;
  private final ThreadPoolExecutor workers;
  private final Set<UUID> polling;
  private final BooleanSupplier sessionAlive;
  private final Runnable onSessionGone;
  private final LongSupplier nanoClock;
  private final long[] periodNanos;
  private final long[] nextDue;

  private ScheduledFuture<?> pending; // guarded by this
  private volatile boolean cancelled;

  SessionPoll(
      UUID sessionId,
      List<SessionEventWatcher> watchers,
      ScheduledExecutorService scheduler,
      ThreadPoolExecutor workers,
      Set<UUID> polling,
      BooleanSupplier sessionAlive,
      Runnable onSessionGone,
      LongSupplier nanoClock) {
    this.sessionId = sessionId;
    this.watchers = List.copyOf(watchers);
    this.scheduler = scheduler;
    this.workers = workers;
    this.polling = polling;
    this.sessionAlive = sessionAlive;
    this.onSessionGone = onSessionGone;
    this.nanoClock = nanoClock;
    this.periodNanos = new long[this.watchers.size()];
    this.nextDue = new long[this.watchers.size()];
  }

  /** Schedules the first run. Every watcher first ticks one period from now. */
  void start() {
    long now = nanoClock.getAsLong();
    for (int i = 0; i < periodNanos.length; i++) {
      periodNanos[i] =
          TimeUnit.MILLISECONDS.toNanos(Math.max(MIN_PERIOD_MS, watchers.get(i).periodMs()));
      nextDue[i] = now + periodNanos[i];
    }
    scheduleNext();
  }

  /**
   * Stops further runs and drops a queued one. An in-flight watcher tick finishes, but no other
   * watcher starts.
   */
  synchronized void cancel() {
    cancelled = true;
    if (pending != null) {
      pending.cancel(false);
    }
    workers.remove(this);
  }

  /** Runs on the scheduler, so it must not block. */
  private synchronized void dispatch() {
    if (cancelled) {
      return;
    }
    try {
      workers.execute(this);
    } catch (RejectedExecutionException e) {
      log.debug("watcher poll not run session={}: watcher pool shut down", sessionId);
    }
  }

  @Override
  public void run() {
    boolean claimed = polling.add(sessionId);
    try {
      long startedAt = nanoClock.getAsLong();
      for (int i = 0; i < nextDue.length; i++) {
        if (nextDue[i] - startedAt > 0) {
          continue;
        }
        if (cancelled) {
          return;
        }
        if (claimed) {
          if (!sessionAlive.getAsBoolean()) {
            // Session has been removed (manual close or reaper). Self-cancel.
            onSessionGone.run();
            return;
          }
          tick(watchers.get(i));
        }
        long overdue = Math.max(0, nanoClock.getAsLong() - nextDue[i]);
        nextDue[i] += (overdue / periodNanos[i] + 1) * periodNanos[i];
      }
    } finally {
      if (claimed) {
        polling.remove(sessionId);
      }
      scheduleNext();
    }
  }

  private void tick(SessionEventWatcher watcher) {
    try {
      watcher.tick();
    } catch (Throwable t) {
      log.debug(
          "watcher tick threw session={} watcher={}: {}",
          sessionId,
          watcher.getClass().getSimpleName(),
          t.toString());
    }
  }

  private synchronized void scheduleNext() {
    if (cancelled) {
      return;
    }
    long now = nanoClock.getAsLong();
    long delay = Long.MAX_VALUE;
    for (long due : nextDue) {
      delay = Math.min(delay, due - now);
    }
    try {
      pending = scheduler.schedule(this::dispatch, Math.max(0, delay), TimeUnit.NANOSECONDS);
    } catch (RejectedExecutionException e) {
      log.debug("watcher poll not rescheduled session={}: scheduler shut down", sessionId);
    }
  }
}
