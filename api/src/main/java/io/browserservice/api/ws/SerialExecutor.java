package io.browserservice.api.ws;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.MDC;

/**
 * Runs one WS connection's commands on a shared pool, in submission order and one at a time.
 *
 * <p>At most one drain step per instance is queued or running in the pool, so the pool's queue
 * holds no more than one entry per connection. Each step runs a single task and then resubmits,
 * putting the connection behind the others that are waiting: a connection with a deep backlog
 * cannot monopolize a worker.
 *
 * <p>The worker thread is only borrowed, so its interrupt status and MDC are cleared after each
 * task. {@link #shutdownNow} interrupts the worker only while it is running this instance's task.
 */
public final class SerialExecutor implements Executor {

  private final Executor pool;

  // All mutable state below is guarded by "this".
  private final Queue<Runnable> tasks = new ArrayDeque<>();
  private boolean scheduled;
  private boolean shutdown;
  private Thread runner;

  /** Creates an executor for one connection that borrows threads from {@code pool}. */
  public SerialExecutor(Executor pool) {
    this.pool = pool;
  }

  /**
   * Queues {@code task} behind any previously submitted ones.
   *
   * @throws RejectedExecutionException if this executor or the underlying pool is shut down
   */
  @Override
  public synchronized void execute(Runnable task) {
    if (shutdown) {
      throw new RejectedExecutionException("connection executor is shut down");
    }
    tasks.add(task);
    if (!scheduled) {
      schedule();
    }
  }

  /**
   * Drops every queued task and interrupts the running one, if any. Does not wait for it to finish.
   */
  public synchronized void shutdownNow() {
    shutdown = true;
    tasks.clear();
    if (runner != null) {
      runner.interrupt();
    }
  }

  private synchronized void schedule() {
    boolean accepted = false;
    try {
      pool.execute(this::runNext);
      accepted = true;
    } finally {
      scheduled = accepted;
      if (!accepted) {
        // The pool only refuses work when the application is stopping; nothing queued can run.
        tasks.clear();
      }
    }
  }

  private void runNext() {
    Runnable task;
    synchronized (this) {
      task = tasks.poll();
      if (task == null) {
        scheduled = false;
        return;
      }
      runner = Thread.currentThread();
    }
    try {
      task.run();
    } finally {
      finishTask();
    }
  }

  // Null is how "no task running" is recorded; shutdownNow() must not see a returned worker.
  @SuppressWarnings("PMD.NullAssignment")
  private synchronized void finishTask() {
    // Cleared under the same monitor shutdownNow() interrupts under, so a late interrupt can never
    // reach whatever this worker picks up next.
    runner = null;
    Thread.interrupted();
    MDC.clear();
    if (tasks.isEmpty()) {
      scheduled = false;
    } else {
      schedule();
    }
  }
}
