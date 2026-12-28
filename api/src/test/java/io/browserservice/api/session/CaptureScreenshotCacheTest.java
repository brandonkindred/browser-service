package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.CaptureEvictedException;
import io.browserservice.api.error.CaptureExpiredException;
import io.browserservice.api.error.CaptureNotFoundException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class CaptureScreenshotCacheTest {

  private static final CallerId ALICE = CallerId.of("acme", "alice");

  @Test
  void putAndGetRoundTripsWithDefaultTtl() {
    CaptureScreenshotCache cache =
        new CaptureScreenshotCache(props(60), 1 << 20, new SimpleMeterRegistry());
    byte[] payload = new byte[] {1, 2, 3};

    UUID id = cache.put(ALICE, payload, 100, 50);
    CaptureScreenshotCache.CaptureEntry entry = cache.get(id, ALICE);

    assertThat(entry.pngBytes()).isEqualTo(payload);
    assertThat(entry.width()).isEqualTo(100);
    assertThat(entry.height()).isEqualTo(50);
    assertThat(cache.defaultTtl()).isEqualTo(Duration.ofSeconds(60));
  }

  @Test
  void getUnknownIdThrowsCaptureNotFound() {
    CaptureScreenshotCache cache =
        new CaptureScreenshotCache(props(60), 1 << 20, new SimpleMeterRegistry());
    assertThatThrownBy(() -> cache.get(UUID.randomUUID(), ALICE))
        .isInstanceOf(CaptureNotFoundException.class);
  }

  @Test
  void expiredEntryThrowsCaptureExpired() throws InterruptedException {
    CaptureScreenshotCache cache =
        new CaptureScreenshotCache(props(60), 1 << 20, new SimpleMeterRegistry());
    UUID id = cache.put(ALICE, new byte[] {9}, 1, 1, Duration.ofMillis(1));
    Thread.sleep(5);

    assertThatThrownBy(() -> cache.get(id, ALICE)).isInstanceOf(CaptureExpiredException.class);
    // Second fetch should now be "not found" — the expired entry was evicted.
    assertThatThrownBy(() -> cache.get(id, ALICE)).isInstanceOf(CaptureNotFoundException.class);
  }

  @Test
  void anotherCallersCaptureIsNotFound() {
    CaptureScreenshotCache cache =
        new CaptureScreenshotCache(props(60), 1 << 20, new SimpleMeterRegistry());
    UUID id = cache.put(ALICE, new byte[] {1}, 1, 1);
    UUID expired = cache.put(ALICE, new byte[] {2}, 1, 1, Duration.ofSeconds(-1));

    for (CallerId other :
        new CallerId[] {CallerId.of("acme", "bob"), CallerId.of("other", "alice")}) {
      assertThatThrownBy(() -> cache.get(id, other)).isInstanceOf(CaptureNotFoundException.class);
      assertThatThrownBy(() -> cache.get(expired, other))
          .isInstanceOf(CaptureNotFoundException.class);
    }
    assertThatThrownBy(() -> cache.get(expired, ALICE)).isInstanceOf(CaptureExpiredException.class);
  }

  @Test
  void reapRemovesExpiredEntries() throws InterruptedException {
    CaptureScreenshotCache cache =
        new CaptureScreenshotCache(props(60), 1 << 20, new SimpleMeterRegistry());
    UUID expired = cache.put(ALICE, new byte[] {1}, 1, 1, Duration.ofMillis(1));
    UUID alive = cache.put(ALICE, new byte[] {2}, 1, 1, Duration.ofSeconds(60));
    Thread.sleep(5);

    cache.reap();

    assertThatThrownBy(() -> cache.get(expired, ALICE))
        .isInstanceOf(CaptureNotFoundException.class);
    assertThat(cache.get(alive, ALICE).pngBytes()).isEqualTo(new byte[] {2});
  }

  @Test
  void oldestCapturesAreEvictedFirstToStayUnderTheLimit() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    CaptureScreenshotCache cache = new CaptureScreenshotCache(props(60), 10, meters);
    UUID first = cache.put(ALICE, new byte[4], 1, 1);
    UUID second = cache.put(ALICE, new byte[4], 1, 1);

    UUID third = cache.put(ALICE, new byte[4], 1, 1);

    assertThatThrownBy(() -> cache.get(first, ALICE)).isInstanceOf(CaptureEvictedException.class);
    assertThatThrownBy(() -> cache.get(first, CallerId.of("acme", "bob")))
        .isInstanceOf(CaptureNotFoundException.class);
    assertThat(cache.get(second, ALICE)).isNotNull();
    assertThat(cache.get(third, ALICE)).isNotNull();
    assertThat(meters.get("browserservice.capture.cache.bytes").gauge().value()).isEqualTo(8);
    assertThat(meters.get("browserservice.capture.cache.evictions").counter().count()).isEqualTo(1);
  }

  @Test
  void captureLargerThanTheLimitIsNotStoredAndEvictsNothing() {
    CaptureScreenshotCache cache =
        new CaptureScreenshotCache(props(60), 10, new SimpleMeterRegistry());
    UUID kept = cache.put(ALICE, new byte[10], 1, 1);

    UUID tooBig = cache.put(ALICE, new byte[11], 1, 1);

    assertThatThrownBy(() -> cache.get(tooBig, ALICE)).isInstanceOf(CaptureEvictedException.class);
    assertThat(cache.get(kept, ALICE)).isNotNull();
    assertThat(cache.sizeBytes()).isEqualTo(10);
  }

  @Test
  void expiryReleasesBytes() {
    CaptureScreenshotCache cache =
        new CaptureScreenshotCache(props(60), 10, new SimpleMeterRegistry());
    UUID fetched = cache.put(ALICE, new byte[3], 1, 1, Duration.ofSeconds(-1));
    cache.put(ALICE, new byte[4], 1, 1, Duration.ofSeconds(-1));

    assertThatThrownBy(() -> cache.get(fetched, ALICE)).isInstanceOf(CaptureExpiredException.class);
    assertThat(cache.sizeBytes()).isEqualTo(4);
    cache.reap();
    assertThat(cache.sizeBytes()).isZero();
  }

  @Test
  void concurrentWritesStayUnderTheLimit() throws Exception {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    CaptureScreenshotCache cache = new CaptureScreenshotCache(props(60), 100, meters);
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Callable<Long>> writes =
          Collections.nCopies(
              800,
              () -> {
                cache.put(ALICE, new byte[7], 1, 1);
                return cache.sizeBytes();
              });
      for (Future<Long> size : pool.invokeAll(writes)) {
        assertThat(size.get()).isLessThanOrEqualTo(100);
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(cache.sizeBytes()).isEqualTo(98);
    assertThat(meters.get("browserservice.capture.cache.evictions").counter().count())
        .isEqualTo(786);
  }

  private static EngineProperties props(int absoluteSeconds) {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, absoluteSeconds, 5, 1000),
        new EngineProperties.SeleniumProps("", 0, 0, 0, false, 0),
        new EngineProperties.AppiumProps("", "", "", 0, 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
