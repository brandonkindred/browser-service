package io.browserservice.api.web;

import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.gateway.Surface;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.ext.Provider;

/**
 * Runs the rate limit step on HTTP requests, after {@link CallerClaimsFilter}, so the caller is
 * already known.
 */
@Provider
@Priority(Priorities.AUTHORIZATION)
public class RateLimitFilter implements ContainerRequestFilter {

  private final CallerContext callers;
  private final CommandGateway gateway;

  /** Constructs the filter. */
  @Inject
  public RateLimitFilter(CallerContext callers, CommandGateway gateway) {
    this.callers = callers;
    this.gateway = gateway;
  }

  @Override
  public void filter(ContainerRequestContext request) {
    Surface.of(request.getUriInfo().getPath())
        .ifPresent(surface -> gateway.admit(surface, callers::id));
  }
}
