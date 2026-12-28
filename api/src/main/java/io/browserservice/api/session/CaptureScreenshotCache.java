package io.browserservice.api.session;

import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.CaptureExpiredException;
import io.browserservice.api.error.CaptureNotFoundException;
import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Singleton
public class CaptureScreenshotCache {

  public record CaptureEntry(
      CallerId owner, byte[] pngBytes, int width, int height, Instant expiresAt) {}

  private final ConcurrentHashMap<UUID, CaptureEntry> entries = new ConcurrentHashMap<>();
  private final Duration defaultTtl;

  public CaptureScreenshotCache(EngineProperties props) {
    this.defaultTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
  }

  public UUID put(CallerId owner, byte[] pngBytes, int width, int height) {
    return put(owner, pngBytes, width, height, defaultTtl);
  }

  public UUID put(CallerId owner, byte[] pngBytes, int width, int height, Duration ttl) {
    Objects.requireNonNull(owner, "owner");
    UUID id = UUID.randomUUID();
    entries.put(id, new CaptureEntry(owner, pngBytes, width, height, Instant.now().plus(ttl)));
    return id;
  }

  /**
   * Returns the capture if {@code caller} owns it. Another caller's capture is reported as unknown,
   * even once expired, so a fetch never reveals that the id exists.
   */
  public CaptureEntry get(UUID id, CallerId caller) {
    CaptureEntry entry = entries.get(id);
    if (entry == null || !entry.owner().equals(caller)) {
      throw new CaptureNotFoundException(id);
    }
    if (Instant.now().isAfter(entry.expiresAt())) {
      entries.remove(id);
      throw new CaptureExpiredException(id);
    }
    return entry;
  }

  public Duration defaultTtl() {
    return defaultTtl;
  }

  @Scheduled(every = "30s")
  public void reap() {
    Instant now = Instant.now();
    entries.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
  }
}
