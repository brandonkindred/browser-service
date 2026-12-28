package io.browserservice.api.session;

import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.GridExhaustedException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.Startup;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Leases the configured Selenium replicas, so that no replica holds more than {@code
 * browserservice.selenium.replica-capacity} sessions from this pod. Each lease goes to the replica
 * with the fewest leases in use; replicas that tie take turns. A full pool fails at once rather
 * than queueing the caller. Health is not checked.
 *
 * <p>A lease carries the replica's URL as configured, which is what {@link
 * com.looksee.browser.config.SeleniumCredentials} needs to find the replica's token.
 *
 * <p>Replicas serve one tenant after another. A capacity above 1 makes tenants share a replica at
 * the same time, so leave it at 1 unless every caller trusts every other.
 */
@Singleton
@Startup
public final class GridPool {

  static final String LEASES_GAUGE = "bs_grid_leases_in_use";

  private final List<Replica> replicas;
  private final int capacity;

  // Where the search for the least loaded replica starts; guarded by this.
  private int turn;

  /** Takes the replicas and their capacity from configuration. */
  @Inject
  public GridPool(
      EngineProperties props,
      @ConfigProperty(name = "browserservice.selenium.replica-capacity", defaultValue = "1")
          int capacity,
      MeterRegistry meters) {
    if (capacity < 1) {
      throw new IllegalArgumentException(
          "browserservice.selenium.replica-capacity must be a positive integer, got " + capacity);
    }
    this.capacity = capacity;

    // A replica listed twice must not get twice the capacity.
    Map<String, Replica> byName = new LinkedHashMap<>();
    for (String entry : props.selenium().urls().split(",")) {
      String url = entry.trim();
      if (!url.isEmpty()) {
        byName.putIfAbsent(name(url), new Replica(url));
      }
    }
    this.replicas = List.copyOf(byName.values());

    byName.forEach(
        (name, replica) ->
            Gauge.builder(LEASES_GAUGE, replica.inUse, AtomicInteger::get)
                .description("Selenium sessions currently leased on a replica")
                .tag("replica", name)
                .register(meters));
  }

  /** The most leases that can be out at once. */
  public int totalCapacity() {
    return Math.multiplyExact(replicas.size(), capacity);
  }

  /**
   * Takes a slot on the least loaded replica. The caller must {@linkplain Lease#release() release}
   * it once the browser is gone, including when creating the browser fails.
   *
   * @throws GridExhaustedException if every replica is at capacity
   * @throws IllegalStateException if no Selenium URLs are configured
   */
  public synchronized Lease acquire() {
    if (replicas.isEmpty()) {
      throw new IllegalStateException(
          "No Selenium URLs configured. Set browserservice.selenium.urls.");
    }
    int chosen = -1;
    int fewest = capacity;
    for (int i = 0; i < replicas.size(); i++) {
      int index = (turn + i) % replicas.size();
      int inUse = replicas.get(index).inUse.get();
      if (inUse < fewest) {
        chosen = index;
        fewest = inUse;
      }
    }
    if (chosen < 0) {
      throw new GridExhaustedException(replicas.size(), capacity);
    }
    turn = (chosen + 1) % replicas.size();
    Replica replica = replicas.get(chosen);
    replica.inUse.incrementAndGet();
    return new Lease(replica);
  }

  // Metric labels are widely readable, so leave out any credentials in the URL.
  private static String name(String url) {
    return url.replaceFirst("://[^/?#]*@", "://")
        .replaceFirst("[?#].*", "")
        .replaceFirst("/+$", "");
  }

  private static final class Replica {

    private final String url;
    private final AtomicInteger inUse = new AtomicInteger();

    Replica(String url) {
      this.url = url;
    }
  }

  /** One session's slot on a replica. Safe to release from any thread. */
  public static final class Lease {

    private final Replica replica;
    private final AtomicBoolean released = new AtomicBoolean();

    private Lease(Replica replica) {
      this.replica = replica;
    }

    /** The replica's URL, verbatim from the configuration apart from surrounding spaces. */
    public String url() {
      return replica.url;
    }

    /** Gives the slot back. Later calls do nothing. */
    public void release() {
      if (released.compareAndSet(false, true)) {
        replica.inUse.decrementAndGet();
      }
    }
  }
}
