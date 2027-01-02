package io.browserservice.api.web;

import io.browserservice.api.audit.ClientAddress;
import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.gateway.Surface;
import io.browserservice.api.webdriver.WebDriverCallerHolder;
import io.vertx.ext.web.RoutingContext;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.ext.Provider;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * Adds the caller, token id and client address to the request context of each REST and {@code
 * /wd/hub} request.
 */
@Provider
@Priority(Priorities.AUTHORIZATION)
public class AuditContextFilter implements ContainerRequestFilter {

  private final ClientAddress clientAddress;
  private final Instance<JsonWebToken> token;
  private final CallerContext callers;
  private final CommandGateway gateway;

  @Context RoutingContext routing;

  /** Creates the filter. */
  @Inject
  public AuditContextFilter(
      ClientAddress clientAddress,
      Instance<JsonWebToken> token,
      CallerContext callers,
      CommandGateway gateway) {
    this.clientAddress = clientAddress;
    this.token = token;
    this.callers = callers;
    this.gateway = gateway;
  }

  @Override
  public void filter(ContainerRequestContext request) {
    String forwardedFor = request.getHeaderString("X-Forwarded-For");
    String peer =
        routing == null || routing.request().remoteAddress() == null
            ? null
            : routing.request().remoteAddress().hostAddress();
    // RequestIdFilter has opened the context: it runs first on every request.
    gateway.describe(
        Surface.of(request.getUriInfo().getPath()).orElse(null),
        new CommandGateway.Origin(
            WebDriverCallerHolder.get(request),
            token.get().getTokenID(),
            clientAddress.resolve(forwardedFor, peer),
            forwardedFor),
        callers::id);
  }
}
