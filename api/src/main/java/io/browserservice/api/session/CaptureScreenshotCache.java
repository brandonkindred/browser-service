package io.browserservice.api.session;

import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.CaptureEvictedException;
import io.browserservice.api.error.CaptureExpiredException;
import io.browserservice.api.error.CaptureNotFoundException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Holds deferred capture screenshots on the heap, up to a fixed number of PNG bytes. When a new
 * capture does not fit, the oldest ones are evicted. All access is synchronized, so the byte count
 * cannot drift from the entries under concurrent writes.
 */
@Singleton
public class CaptureScreenshotCache {

  /** How many evicted ids are remembered, so their fetch can say why they are gone. */
  static final int MAX_TOMBSTONES = 10_000;

  public record CaptureEntry(
      CallerId owner, byte[] pngBytes, int width, int height, Instant expiresAt) {}

  private record Tombstone(CallerId owner, Instant expiresAt) {}

  private final LinkedHashMap<UUID, CaptureEntry> entries = new LinkedHashMap<>();
  private final LinkedHashMap<UUID, Tombstone> evicted =
      new LinkedHashMap<>() {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Tombstone> eldest) {
          return size() > MAX_TOMBSTONES;
        }
      };
  private final Duration defaultTtl;
  private final long maxBytes;
  private final Counter evictions;
  private long bytes;

  public CaptureScreenshotCache(
      EngineProperties props,
      @ConfigProperty(name = "browserservice.capture.cache-max-bytes") long maxBytes,
      MeterRegistry meters) {
    this.defaultTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
    this.maxBytes = maxBytes;
    this.evictions = meters.counter("browserservice.capture.cache.evictions");
    Gauge.builder("browserservice.capture.cache.bytes", this, CaptureScreenshotCache::sizeBytes)
        .baseUnit("bytes")
        .register(meters);
  }

  public UUID put(CallerId owner, byte[] pngBytes, int width, int height) {
    return put(owner, pngBytes, width, height, defaultTtl);
  }

  /**
   * Stores a capture and returns its id. A capture larger than the whole limit is not stored; its
   * id reports it as evicted.
   */
  public synchronized UUID put(
      CallerId owner, byte[] pngBytes, int width, int height, Duration ttl) {
    Objects.requireNonNull(owner, "owner");
    UUID id = UUID.randomUUID();
    Instant expiresAt = Instant.now().plus(ttl);
    if (pngBytes.length > maxBytes) {
      recordEviction(id, owner, expiresAt);
      return id;
    }
    Iterator<Map.Entry<UUID, CaptureEntry>> oldest = entries.entrySet().iterator();
    while (bytes + pngBytes.length > maxBytes) {
      Map.Entry<UUID, CaptureEntry> victim = oldest.next();
      CaptureEntry entry = victim.getValue();
      oldest.remove();
      bytes -= entry.pngBytes().length;
      // An expired entry the reaper has not reached yet is not an eviction.
      if (!Instant.now().isAfter(entry.expiresAt())) {
        recordEviction(victim.getKey(), entry.owner(), entry.expiresAt());
      }
    }
    entries.put(id, new CaptureEntry(owner, pngBytes, width, height, expiresAt));
    bytes += pngBytes.length;
    return id;
  }

  /**
   * Returns the capture if {@code caller} owns it. Another caller's capture is reported as unknown,
   * even once expired or evicted, so a fetch never reveals that the id exists.
   */
  public synchronized CaptureEntry get(UUID id, CallerId caller) {
    CaptureEntry entry = entries.get(id);
    if (entry == null) {
      Tombstone tombstone = evicted.get(id);
      if (tombstone != null && tombstone.owner().equals(caller)) {
        throw new CaptureEvictedException(id);
      }
      throw new CaptureNotFoundException(id);
    }
    if (!entry.owner().equals(caller)) {
      throw new CaptureNotFoundException(id);
    }
    if (Instant.now().isAfter(entry.expiresAt())) {
      entries.remove(id);
      bytes -= entry.pngBytes().length;
      throw new CaptureExpiredException(id);
    }
    return entry;
  }

  public Duration defaultTtl() {
    return defaultTtl;
  }

  /** PNG bytes currently held. */
  public synchronized long sizeBytes() {
    return bytes;
  }

  @Scheduled(every = "30s")
  public synchronized void reap() {
    Instant now = Instant.now();
    Iterator<CaptureEntry> it = entries.values().iterator();
    while (it.hasNext()) {
      CaptureEntry entry = it.next();
      if (now.isAfter(entry.expiresAt())) {
        it.remove();
        bytes -= entry.pngBytes().length;
      }
    }
    evicted.values().removeIf(t -> now.isAfter(t.expiresAt()));
  }

  private void recordEviction(UUID id, CallerId owner, Instant expiresAt) {
    evicted.put(id, new Tombstone(owner, expiresAt));
    evictions.increment();
  }
}
