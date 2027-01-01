package io.browserservice.api.web;

import io.browserservice.api.audit.AuditContext;
import io.browserservice.api.audit.ClientAddress;
import io.browserservice.api.context.CallContext;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.webdriver.WebDriverCallerHolder;
import io.vertx.ext.web.RoutingContext;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.ext.Provider;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * Adds the caller, token id and client address to the {@link CallContext} of each REST and {@code
 * /wd/hub} request.
 */
@Provider
@Priority(Priorities.AUTHORIZATION)
public class AuditContextFilter implements ContainerRequestFilter, ContainerResponseFilter {

  private final ClientAddress clientAddress;
  private final Instance<JsonWebToken> token;
  private final CallerContext callers;

  @Context RoutingContext routing;

  /** Creates the filter. */
  @Inject
  public AuditContextFilter(
      ClientAddress clientAddress, Instance<JsonWebToken> token, CallerContext callers) {
    this.clientAddress = clientAddress;
    this.token = token;
    this.callers = callers;
  }

  @Override
  public void filter(ContainerRequestContext request) {
    String forwardedFor = request.getHeaderString("X-Forwarded-For");
    String peer =
        routing == null || routing.request().remoteAddress() == null
            ? null
            : routing.request().remoteAddress().hostAddress();
    // RequestIdFilter has opened it: it runs first on every request.
    CallContext.open(
        CallContext.current()
            .authenticated(
                caller(request),
                token.get().getTokenID(),
                clientAddress.resolve(forwardedFor, peer),
                forwardedFor));
  }

  @Override
  public void filter(ContainerRequestContext request, ContainerResponseContext response) {
    AuditContext.clear();
  }

  // Both kinds of caller have been checked by now; other paths have none.
  private CallerId caller(ContainerRequestContext request) {
    CallerId apiKeyCaller = WebDriverCallerHolder.get(request);
    if (apiKeyCaller != null) {
      return apiKeyCaller;
    }
    String path = request.getUriInfo().getPath();
    return RateLimitFilter.isLimited(path) ? callers.id() : null;
  }
}
