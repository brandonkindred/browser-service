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
 * Forces the {@link CallerContext} claim check to run before JAX-RS body binding on every {@code
 * /v1/*} request. Without this filter the resolution lazily fires inside the resource method (via
 * {@code callers.id()}), which means an invalid request body would surface as a {@code 400
 * validation_failed} for a JWT that is missing {@code tenant_id} — contradicting the documented
 * contract that bearer-token failures always return {@code 401}.
 *
 * <p>quarkus-oidc has already validated the token's signature / issuer / audience / expiry by the
 * time JAX-RS filters run (path-permission rule on {@code /v1/*} is {@code authenticated}). This
 * filter only enforces the additional claim contract — {@code sub} present, {@code tenant_id}
 * present and well-formed, both fit {@link io.browserservice.api.session.CallerId#MAX_HALF_LENGTH}.
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
public class CallerClaimsFilter implements ContainerRequestFilter {

  private final CallerContext callers;
  private final CommandGateway gateway;

  /** Constructs the filter with the request-scoped caller context. */
  @Inject
  public CallerClaimsFilter(CallerContext callers, CommandGateway gateway) {
    this.callers = callers;
    this.gateway = gateway;
  }

  @Override
  public void filter(ContainerRequestContext request) {
    // A failure throws CallerUnidentifiedException, which GlobalExceptionHandler answers with 401.
    Surface.of(request.getUriInfo().getPath())
        .ifPresent(surface -> gateway.identify(surface, callers::id));
  }
}
