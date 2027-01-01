package io.browserservice.api.web;

import io.browserservice.api.error.RateLimitExceededException;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.ext.Provider;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Rejects {@code /v1/*} requests from a caller that has exhausted its rate limit. Runs after {@link
 * CallerClaimsFilter}, so the caller is already known.
 *
 * <p>{@code /wd/hub} is deliberately not limited: a {@code RemoteWebDriver} client sends one
 * request per browser command. Those callers are authenticated by API key, not JWT.
 */
@Provider
@Priority(Priorities.AUTHORIZATION)
public class RateLimitFilter implements ContainerRequestFilter {

  private final CallerContext callers;
  private final CallerRateLimiter limiter;
  private final boolean enabled;

  /** Constructs the filter. */
  @Inject
  public RateLimitFilter(
      CallerContext callers,
      CallerRateLimiter limiter,
      @ConfigProperty(name = "browserservice.rate-limit.enabled", defaultValue = "true")
          boolean enabled) {
    this.callers = callers;
    this.limiter = limiter;
    this.enabled = enabled;
  }

  @Override
  public void filter(ContainerRequestContext request) {
    if (!enabled || !isLimited(request.getUriInfo().getPath())) {
      return;
    }
    long retryAfterSeconds = limiter.tryAcquire(RateLimitSurface.REST, callers.id());
    if (retryAfterSeconds > 0) {
      throw new RateLimitExceededException(retryAfterSeconds);
    }
  }

  static boolean isLimited(String path) {
    if (path == null) {
      return false;
    }
    String normalized = path.startsWith("/") ? path.substring(1) : path;
    return "v1".equals(normalized) || normalized.startsWith("v1/");
  }
}
