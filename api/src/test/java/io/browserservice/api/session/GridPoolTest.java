package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.error.GridExhaustedException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GridPoolTest {

  private static final String A = "http://a:4444/wd/hub";
  private static final String B = "http://b:4444/wd/hub";

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private GridPool pool(String urls, int capacity) {
    var selenium = new EngineProperties.SeleniumProps(urls, 1000, 1000, 0, false, 0);
    return new GridPool(
        new EngineProperties(null, selenium, null, null, null, null), capacity, meters);
  }

  private double inUse(String replica) {
    return meters.get(GridPool.LEASES_GAUGE).tag("replica", replica).gauge().value();
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 3})
  void leasesAreGrantedOnlyUpToCapacity(int capacity) {
    GridPool pool = pool(A + "," + B, capacity);

    List<String> urls =
        IntStream.range(0, 2 * capacity).mapToObj(i -> pool.acquire().url()).toList();

    assertThat(urls).filteredOn(A::equals).hasSize(capacity);
    assertThat(urls).filteredOn(B::equals).hasSize(capacity);
    assertThatThrownBy(pool::acquire).isInstanceOf(GridExhaustedException.class);
  }

  @Test
  void theLeastLoadedReplicaIsChosen() {
    GridPool pool = pool(A + "," + B, 3);
    var first = pool.acquire();
    assertThat(first.url()).isEqualTo(A);
    assertThat(pool.acquire().url()).isEqualTo(B);
    pool.acquire();
    pool.acquire();

    first.release();

    assertThat(pool.acquire().url()).isEqualTo(A);
  }

  // A replica that fails every create must not be handed out every time.
  @Test
  void idleReplicasTakeTurns() {
    GridPool pool = pool(A + "," + B, 1);
    List<String> urls = new ArrayList<>();

    for (int i = 0; i < 4; i++) {
      var lease = pool.acquire();
      urls.add(lease.url());
      lease.release();
    }

    assertThat(urls).containsExactly(A, B, A, B);
  }

  @Test
  void releasingTwiceFreesOnlyOneSlot() {
    GridPool pool = pool(A, 2);
    var first = pool.acquire();
    pool.acquire();

    first.release();
    first.release();

    assertThat(inUse(A)).isEqualTo(1);
    pool.acquire();
    assertThatThrownBy(pool::acquire).isInstanceOf(GridExhaustedException.class);
  }

  @Test
  void exhaustionIsItsOwnError() {
    GridPool pool = pool(A, 1);
    pool.acquire();

    assertThatThrownBy(pool::acquire)
        .isInstanceOfSatisfying(
            GridExhaustedException.class,
            e -> {
              ErrorMapper.Mapped mapped = ErrorMapper.map(e, "r");
              assertThat(mapped.status()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE);
              assertThat(mapped.body().code()).isEqualTo("grid_exhausted");
              assertThat(mapped.body().details())
                  .isEqualTo(Map.of("replicas", 1, "capacity_per_replica", 1));
            });
  }

  @Test
  void concurrentCallersNeverExceedCapacity() throws InterruptedException, ExecutionException {
    int capacity = 3;
    int threads = 16;
    GridPool pool = pool(A + "," + B, capacity);
    Map<String, AtomicInteger> held =
        new ConcurrentHashMap<>(Map.of(A, new AtomicInteger(), B, new AtomicInteger()));
    var peak = new AtomicInteger();
    var granted = new AtomicInteger();
    var refused = new AtomicInteger();
    var start = new CountDownLatch(1);

    try (var executor = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> workers = new ArrayList<>();
      for (int t = 0; t < threads; t++) {
        workers.add(
            executor.submit(
                () -> {
                  start.await();
                  for (int i = 0; i < 2000; i++) {
                    try {
                      var lease = pool.acquire();
                      AtomicInteger count = held.get(lease.url());
                      peak.accumulateAndGet(count.incrementAndGet(), Math::max);
                      granted.incrementAndGet();
                      if (ThreadLocalRandom.current().nextBoolean()) {
                        Thread.yield();
                      }
                      count.decrementAndGet();
                      lease.release();
                      lease.release();
                    } catch (GridExhaustedException e) {
                      refused.incrementAndGet();
                    }
                  }
                  return null;
                }));
      }
      start.countDown();
      for (Future<?> worker : workers) {
        worker.get();
      }
    }

    assertThat(peak.get()).isBetween(1, capacity);
    assertThat(granted.get() + refused.get()).isEqualTo(threads * 2000);
    assertThat(inUse(A)).isZero();
    assertThat(inUse(B)).isZero();
    for (int i = 0; i < 2 * capacity; i++) {
      pool.acquire();
    }
    assertThatThrownBy(pool::acquire).isInstanceOf(GridExhaustedException.class);
  }

  @Test
  void leasesInUseAreExposedPerReplica() {
    GridPool pool = pool(A + "," + B, 2);
    assertThat(inUse(A)).isZero();

    var lease = pool.acquire();
    assertThat(lease.url()).isEqualTo(A);
    pool.acquire();
    pool.acquire();

    assertThat(inUse(A)).isEqualTo(2);
    assertThat(inUse(B)).isEqualTo(1);
    lease.release();
    assertThat(inUse(A)).isEqualTo(1);
  }

  @Test
  void credentialsStayInTheLeaseUrlButNotInTheMetric() {
    String fake = "s3cret";
    String url = "https://selenium:" + fake + "@a.run.app/wd/hub/?key=" + fake;

    var lease = pool(url, 1).acquire();

    assertThat(lease.url()).isEqualTo(url);
    assertThat(inUse("https://a.run.app/wd/hub")).isEqualTo(1);
  }

  @Test
  void replicaListedTwiceHasOneCapacity() {
    GridPool pool = pool(" " + A + " ,, " + A + "/", 1);

    assertThat(pool.acquire().url()).isEqualTo(A);
    assertThatThrownBy(pool::acquire).isInstanceOf(GridExhaustedException.class);
  }

  @Test
  void noConfiguredReplicasIsNotExhaustion() {
    GridPool pool = pool("", 1);

    assertThatThrownBy(pool::acquire)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("browserservice.selenium.urls");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void capacityMustBePositive(int capacity) {
    assertThatThrownBy(() -> pool(A, capacity))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("replica-capacity");
  }
}
