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
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Per-caller token buckets. With Redis configured they are shared by every pod; without it, or
 * while Redis is unreachable, each pod limits independently from its own memory.
 */
@ApplicationScoped
public class CallerRateLimiter {

  static final String EXCEEDED_COUNTER = "bs_rate_limit_exceeded";

  /** Most callers that get their own metric series; the rest are counted as {@code other}. */
  static final int MAX_CALLER_TAGS = 1000;

  private final long requestsPerMinute;
  private final long burst;
  private final MeterRegistry meters;
  private final TimeMeter clock;
  private final SharedBuckets shared;
  private final long idleEvictionNanos;
  private final ConcurrentMap<CallerId, Entry> entries = new ConcurrentHashMap<>();
  private final Set<String> taggedCallers = ConcurrentHashMap.newKeySet();

  /** Constructs the limiter from the {@code browserservice.rate-limit.*} settings. */
  @Inject
  public CallerRateLimiter(
      @ConfigProperty(name = "browserservice.rate-limit.requests-per-minute", defaultValue = "100")
          long requestsPerMinute,
      @ConfigProperty(name = "browserservice.rate-limit.burst", defaultValue = "20") long burst,
      MeterRegistry meters,
      SharedBuckets shared) {
    this(requestsPerMinute, burst, meters, TimeMeter.SYSTEM_NANOTIME, shared);
  }

  CallerRateLimiter(
      long requestsPerMinute,
      long burst,
      MeterRegistry meters,
      TimeMeter clock,
      SharedBuckets shared) {
    this.shared = shared;
    this.requestsPerMinute = requestsPerMinute;
    this.burst = burst;
    this.meters = meters;
    this.clock = clock;
    // A bucket idle this long has refilled completely, so dropping it changes nothing.
    this.idleEvictionNanos = TimeUnit.MINUTES.toNanos(1) * burst / requestsPerMinute + 1;
  }

  /**
   * Takes one token from the caller's bucket.
   *
   * @return 0 if the request may proceed, otherwise the whole seconds to wait before retrying
   */
  public long tryAcquire(CallerId caller) {
    OptionalLong sharedWait = shared.tryConsume(caller, requestsPerMinute, burst);
    long waitNanos = sharedWait.isPresent() ? sharedWait.getAsLong() : consumeLocally(caller);
    if (waitNanos == 0) {
      return 0;
    }
    recordRejection(caller);
    return Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos + 999_999_999L));
  }

  private long consumeLocally(CallerId caller) {
    long[] waitNanos = new long[1];
    // Consuming inside compute() keeps eviction from discarding a bucket that is being drawn down.
    entries.compute(
        caller,
        (key, existing) -> {
          Entry entry = existing != null ? existing : new Entry(newBucket());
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
    for (CallerId caller : entries.keySet()) {
      entries.computeIfPresent(
          caller, (key, entry) -> now - entry.lastUsedNanos > idleEvictionNanos ? null : entry);
    }
  }

  int trackedCallers() {
    return entries.size();
  }

  private Bucket newBucket() {
    return Bucket.builder()
        .addLimit(
            limit -> limit.capacity(burst).refillGreedy(requestsPerMinute, Duration.ofMinutes(1)))
        .withCustomTimePrecision(clock)
        .build();
  }

  private void recordRejection(CallerId caller) {
    String tag = caller.value();
    if (!taggedCallers.contains(tag)) {
      if (taggedCallers.size() < MAX_CALLER_TAGS) {
        taggedCallers.add(tag);
      } else {
        tag = "other";
      }
    }
    meters.counter(EXCEEDED_COUNTER, "caller", tag).increment();
  }

  private static final class Entry {
    private final Bucket bucket;
    private long lastUsedNanos;

    private Entry(Bucket bucket) {
      this.bucket = bucket;
    }
  }
}
