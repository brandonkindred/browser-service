package io.browserservice.api.gateway;

import io.browserservice.api.error.RateLimitExceededException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.web.CallerRateLimiter;
import io.browserservice.api.web.RateLimitSurface;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.function.Supplier;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The per-caller limit on commands, for every surface. A REST request over the limit is refused. A
 * WebSocket command over it is counted by the limiter, and still runs unless {@code
 * browserservice.rate-limit.web-socket.enforced} is set. {@code /wd/hub} is deliberately not
 * limited: a {@code RemoteWebDriver} client sends one request per browser command.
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
   * Counts one command against the caller. {@code caller} is asked for only if the command counts.
   *
   * @throws RateLimitExceededException if the caller is over an enforced limit
   */
  public void admit(Surface surface, Supplier<CallerId> caller) {
    if (!enabled) {
      return;
    }
    switch (surface) {
      case REST -> refuse(limiter.tryAcquire(RateLimitSurface.REST, caller.get()));
      case WEB_SOCKET -> {
        long retryAfterSeconds = limiter.tryAcquire(RateLimitSurface.WEB_SOCKET, caller.get());
        if (enforced) {
          refuse(retryAfterSeconds);
        }
      }
      default -> {
        // /wd/hub is not limited.
      }
    }
  }

  private static void refuse(long retryAfterSeconds) {
    if (retryAfterSeconds > 0) {
      throw new RateLimitExceededException(retryAfterSeconds);
    }
  }
}
