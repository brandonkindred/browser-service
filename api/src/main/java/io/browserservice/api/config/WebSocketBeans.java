package io.browserservice.api.config;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Producers the WebSocket layer needs that don't fit naturally inside the {@code @ServerEndpoint}
 * class. Lives in a separate class so the shared scheduler can be injected into both the handler
 * and the watcher coordinator without a construction-time cycle.
 */
@ApplicationScoped
public class WebSocketBeans {

  private final ScheduledExecutorService scheduler;

  private final ExecutorService commandPool;

  @Inject
  public WebSocketBeans(
      @ConfigProperty(name = "browserservice.web-socket.command-pool-size", defaultValue = "64")
          int commandPoolSize) {
    this.commandPool = newCommandPool(commandPoolSize);
    AtomicInteger counter = new AtomicInteger();
    this.scheduler =
        Executors.newScheduledThreadPool(
            2,
            r -> {
              Thread t = new Thread(r, "ws-scheduler-" + counter.incrementAndGet());
              t.setDaemon(true);
              return t;
            });
  }

  @Produces
  @Singleton
  @Named("webSocketScheduler")
  public ScheduledExecutorService webSocketScheduler() {
    return scheduler;
  }

  /**
   * Threads that run WS commands, shared by all connections.
   *
   * <p>Platform threads rather than virtual ones: command responses are written while holding a
   * connection's write monitor, which on Java 21 pins a virtual thread's carrier for the whole
   * send, and Selenium calls have not been audited for pinning.
   *
   * <p>The queue is unbounded on purpose. Each connection has at most one entry in it (see {@code
   * SerialExecutor}) and its own command-queue depth limit, so a bounded queue would only add a way
   * to reject commands that were already accepted.
   */
  static ThreadPoolExecutor newCommandPool(int size) {
    AtomicInteger counter = new AtomicInteger();
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(
            size,
            size,
            60,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            r -> {
              Thread t = new Thread(r, "ws-cmd-" + counter.incrementAndGet());
              t.setDaemon(true);
              return t;
            });
    pool.allowCoreThreadTimeOut(true);
    return pool;
  }

  @Produces
  @Singleton
  @Named("webSocketCommandPool")
  public ExecutorService webSocketCommandPool() {
    // Wrapped so injectors cannot resize or reconfigure the shared pool.
    return Executors.unconfigurableExecutorService(commandPool);
  }

  @PreDestroy
  public void shutdown() {
    scheduler.shutdownNow();
    commandPool.shutdownNow();
    try {
      scheduler.awaitTermination(2, TimeUnit.SECONDS);
      commandPool.awaitTermination(2, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
