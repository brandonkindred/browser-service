package io.browserservice.api.web;

import io.browserservice.api.session.CallerId;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeMeter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Per-caller token buckets, one for each {@link RateLimitSurface}. With Redis configured they are
 * shared by every pod; without it, or while Redis is unreachable, each pod limits independently
 * from its own memory.
 */
@ApplicationScoped
public class CallerRateLimiter {

  static final String EXCEEDED_COUNTER = "bs_rate_limit_exceeded";
  static final String WEB_SOCKET_EXCEEDED_COUNTER = "bs_ws_rate_limit_exceeded";

  /** Most callers that get their own metric series; the rest are counted as {@code other}. */
  static final int MAX_CALLER_TAGS = 1000;

  private final Map<RateLimitSurface, Limit> limits;
  private final MeterRegistry meters;
  private final TimeMeter clock;
  private final SharedBuckets shared;
  private final ConcurrentMap<Key, Entry> entries = new ConcurrentHashMap<>();
  private final Set<String> taggedCallers = ConcurrentHashMap.newKeySet();

  /** Constructs the limiter from the {@code browserservice.rate-limit.*} settings. */
  @Inject
  public CallerRateLimiter(
      @ConfigProperty(name = "browserservice.rate-limit.requests-per-minute", defaultValue = "100")
          long requestsPerMinute,
      @ConfigProperty(name = "browserservice.rate-limit.burst", defaultValue = "20") long burst,
      @ConfigProperty(
              name = "browserservice.rate-limit.web-socket.requests-per-minute",
              defaultValue = "100")
          long webSocketPerMinute,
      @ConfigProperty(name = "browserservice.rate-limit.web-socket.burst", defaultValue = "20")
          long webSocketBurst,
      MeterRegistry meters,
      SharedBuckets shared) {
    this(
        new Limit(requestsPerMinute, burst),
        new Limit(webSocketPerMinute, webSocketBurst),
        meters,
        TimeMeter.SYSTEM_NANOTIME,
        shared);
  }

  CallerRateLimiter(
      Limit rest, Limit webSocket, MeterRegistry meters, TimeMeter clock, SharedBuckets shared) {
    this.limits = Map.of(RateLimitSurface.REST, rest, RateLimitSurface.WEB_SOCKET, webSocket);
    this.meters = meters;
    this.clock = clock;
    this.shared = shared;
  }

  /**
   * Takes one token from the caller's bucket for {@code surface}.
   *
   * @return 0 if the request may proceed, otherwise the whole seconds to wait before retrying
   */
  public long tryAcquire(RateLimitSurface surface, CallerId caller) {
    Limit limit = limits.get(surface);
    OptionalLong sharedWait = shared.tryConsume(surface, caller, limit.perMinute(), limit.burst());
    long waitNanos =
        sharedWait.isPresent()
            ? sharedWait.getAsLong()
            : consumeLocally(new Key(surface, caller), limit);
    if (waitNanos == 0) {
      return 0;
    }
    recordRejection(surface, caller);
    return Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos + 999_999_999L));
  }

  private long consumeLocally(Key bucketKey, Limit limit) {
    long[] waitNanos = new long[1];
    // Consuming inside compute() keeps eviction from discarding a bucket that is being drawn down.
    entries.compute(
        bucketKey,
        (key, existing) -> {
          Entry entry = existing != null ? existing : new Entry(newBucket(limit), limit);
          ConsumptionProbe probe = entry.bucket.tryConsumeAndReturnRemaining(1);
          waitNanos[0] = probe.isConsumed() ? 0 : probe.getNanosToWaitForRefill();
          entry.lastUsedNanos = clock.currentTimeNanos();
          return entry;
        });
    return waitNanos[0];
  }

  @Scheduled(every = "1m")
  void evictIdle() {
    long now = clock.currentTimeNanos();
    for (Key bucketKey : entries.keySet()) {
      entries.computeIfPresent(
          bucketKey,
          (key, entry) -> now - entry.lastUsedNanos > entry.idleEvictionNanos ? null : entry);
    }
  }

  int trackedBuckets() {
    return entries.size();
  }

  private Bucket newBucket(Limit limit) {
    return Bucket.builder()
        .addLimit(
            bandwidth ->
                bandwidth
                    .capacity(limit.burst())
                    .refillGreedy(limit.perMinute(), Duration.ofMinutes(1)))
        .withCustomTimePrecision(clock)
        .build();
  }

  private void recordRejection(RateLimitSurface surface, CallerId caller) {
    String tag = caller.value();
    if (!taggedCallers.contains(tag)) {
      if (taggedCallers.size() < MAX_CALLER_TAGS) {
        taggedCallers.add(tag);
      } else {
        tag = "other";
      }
    }
    String counter =
        surface == RateLimitSurface.REST ? EXCEEDED_COUNTER : WEB_SOCKET_EXCEEDED_COUNTER;
    meters.counter(counter, "caller", tag).increment();
  }

  record Limit(long perMinute, long burst) {}

  private record Key(RateLimitSurface surface, CallerId caller) {}

  private static final class Entry {
    private final Bucket bucket;
    // A bucket idle this long has refilled completely, so dropping it changes nothing.
    private final long idleEvictionNanos;
    private long lastUsedNanos;

    private Entry(Bucket bucket, Limit limit) {
      this.bucket = bucket;
      this.idleEvictionNanos = TimeUnit.MINUTES.toNanos(1) * limit.burst() / limit.perMinute() + 1;
    }
  }
}
