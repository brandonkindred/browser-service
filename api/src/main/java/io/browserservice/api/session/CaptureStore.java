package io.browserservice.api.session;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Keeps capture screenshots for deferred fetches. Every implementation enforces ownership: only the
 * caller who stored a capture can read it, and anyone else is told the id is unknown.
 */
public interface CaptureStore {

  /** A stored capture. */
  record CaptureEntry(CallerId owner, byte[] pngBytes, int width, int height, Instant expiresAt) {}

  /** Stores a capture for the default lifetime and returns its new id. */
  UUID put(CallerId owner, byte[] pngBytes, int width, int height);

  /** Stores a capture for {@code ttl} and returns its new id. */
  UUID put(CallerId owner, byte[] pngBytes, int width, int height, Duration ttl);

  /**
   * Returns the capture if {@code caller} owns it.
   *
   * @throws io.browserservice.api.error.CaptureNotFoundException if the id is unknown or belongs to
   *     another caller
   * @throws io.browserservice.api.error.CaptureExpiredException if the caller's capture outlived
   *     its lifetime; an implementation that has already deleted it may report it as not found
   * @throws io.browserservice.api.error.CaptureEvictedException if the caller's capture was dropped
   *     to stay within a size limit
   */
  CaptureEntry get(UUID id, CallerId caller);
}
