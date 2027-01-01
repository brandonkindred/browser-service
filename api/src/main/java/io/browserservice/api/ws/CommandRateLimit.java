package io.browserservice.api.ws;

import io.browserservice.api.session.CallerId;
import io.browserservice.api.web.CallerRateLimiter;
import io.browserservice.api.web.RateLimitSurface;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The per-caller limit on WebSocket commands. It only reports: a command over the limit is counted
 * by the limiter and still runs.
 */
@ApplicationScoped
public class CommandRateLimit {

  private final CallerRateLimiter limiter;
  private final boolean enabled;

  /** Constructs the limit. {@code browserservice.rate-limit.enabled} covers REST and WebSocket. */
  @Inject
  public CommandRateLimit(
      CallerRateLimiter limiter,
      @ConfigProperty(name = "browserservice.rate-limit.enabled", defaultValue = "true")
          boolean enabled) {
    this.limiter = limiter;
    this.enabled = enabled;
  }

  /** Counts one command against {@code caller}. */
  void count(CallerId caller) {
    if (enabled) {
      limiter.tryAcquire(RateLimitSurface.WEB_SOCKET, caller);
    }
  }
}
