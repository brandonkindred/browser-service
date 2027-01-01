package io.browserservice.api.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.browserservice.api.session.CallerId;
import io.github.bucket4j.TimeMeter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CallerRateLimiterTest {

  private final AtomicLong nanos = new AtomicLong();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final CallerRateLimiter limiter =
      new CallerRateLimiter(
          new CallerRateLimiter.Limit(100, 20),
          new CallerRateLimiter.Limit(60, 2),
          meters,
          new TimeMeter() {
            @Override
            public long currentTimeNanos() {
              return nanos.get();
            }

            @Override
            public boolean isWallClockBased() {
              return false;
            }
          },
          (surface, caller, perMinute, burst) -> OptionalLong.empty());

  private final CallerId alice = CallerId.of("acme", "alice");
  private final CallerId bob = CallerId.of("acme", "bob");

  @Test
  void allowsBurstThenRejectsWithRetryAfter() {
    for (int i = 0; i < 20; i++) {
      assertEquals(0, limiter.tryAcquire(RateLimitSurface.REST, alice));
    }
    assertEquals(1, limiter.tryAcquire(RateLimitSurface.REST, alice));
    assertEquals(0, limiter.tryAcquire(RateLimitSurface.REST, bob));
    assertEquals(
        1.0, meters.counter(CallerRateLimiter.EXCEEDED_COUNTER, "caller", "acme:alice").count());
  }

  @Test
  void eachSurfaceHasItsOwnBucketAndCounter() {
    for (int i = 0; i < 2; i++) {
      assertEquals(0, limiter.tryAcquire(RateLimitSurface.WEB_SOCKET, alice));
    }
    assertEquals(1, limiter.tryAcquire(RateLimitSurface.WEB_SOCKET, alice));
    assertEquals(0, limiter.tryAcquire(RateLimitSurface.REST, alice));
    assertEquals(
        1.0,
        meters
            .counter(CallerRateLimiter.WEB_SOCKET_EXCEEDED_COUNTER, "caller", "acme:alice")
            .count());
    assertEquals(
        0.0, meters.counter(CallerRateLimiter.EXCEEDED_COUNTER, "caller", "acme:alice").count());
  }

  @Test
  void refillsAtTheConfiguredRate() {
    for (int i = 0; i < 20; i++) {
      limiter.tryAcquire(RateLimitSurface.REST, alice);
    }
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(600));
    assertEquals(0, limiter.tryAcquire(RateLimitSurface.REST, alice));
    assertEquals(1, limiter.tryAcquire(RateLimitSurface.REST, alice));
  }

  @Test
  void evictsOnlyBucketsThatHaveFullyRefilled() {
    limiter.tryAcquire(RateLimitSurface.REST, alice);
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(10));
    limiter.evictIdle();
    assertEquals(1, limiter.trackedBuckets());
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(3));
    limiter.evictIdle();
    assertEquals(0, limiter.trackedBuckets());
  }

  @Test
  void sharedBucketsTakePrecedenceOverLocalOnes() {
    CallerRateLimiter shared =
        new CallerRateLimiter(
            new CallerRateLimiter.Limit(100, 20),
            new CallerRateLimiter.Limit(60, 2),
            meters,
            TimeMeter.SYSTEM_NANOTIME,
            (surface, caller, perMinute, burst) -> OptionalLong.of(TimeUnit.SECONDS.toNanos(7)));
    assertEquals(7, shared.tryAcquire(RateLimitSurface.REST, alice));
    assertEquals(0, shared.trackedBuckets());
  }
}
