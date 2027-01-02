package io.browserservice.api.gateway;

import io.browserservice.api.error.RateLimitExceededException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.web.CallerRateLimiter;
import io.browserservice.api.web.RateLimitSurface;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The per-caller limit on WebSocket commands. A command over the limit is counted by the limiter.
 * It still runs unless {@code browserservice.rate-limit.web-socket.enforced} is set.
 */
@ApplicationScoped
public class CommandRateLimit {

  private final CallerRateLimiter limiter;
  private final boolean enabled;
  private final boolean enforced;

  /** Constructs the limit. {@code browserservice.rate-limit.enabled} covers REST and WebSocket. */
  @Inject
  public CommandRateLimit(
      CallerRateLimiter limiter,
      @ConfigProperty(name = "browserservice.rate-limit.enabled", defaultValue = "true")
          boolean enabled,
      @ConfigProperty(
              name = "browserservice.rate-limit.web-socket.enforced",
              defaultValue = "false")
          boolean enforced) {
    this.limiter = limiter;
    this.enabled = enabled;
    this.enforced = enforced;
  }

  /**
   * Counts one command against {@code caller}.
   *
   * @throws RateLimitExceededException if the caller is over an enforced limit
   */
  public void admit(CallerId caller) {
    if (!enabled) {
      return;
    }
    long retryAfterSeconds = limiter.tryAcquire(RateLimitSurface.WEB_SOCKET, caller);
    if (enforced && retryAfterSeconds > 0) {
      throw new RateLimitExceededException(retryAfterSeconds);
    }
  }
}
