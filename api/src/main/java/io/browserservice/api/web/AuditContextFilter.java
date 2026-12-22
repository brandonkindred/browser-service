package io.browserservice.api.web;

import io.browserservice.api.audit.AuditContext;
import io.browserservice.api.audit.ClientAddress;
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

/** Fills {@link AuditContext} for each REST and {@code /wd/hub} request. */
@Provider
@Priority(Priorities.AUTHORIZATION)
public class AuditContextFilter implements ContainerRequestFilter, ContainerResponseFilter {

  private final ClientAddress clientAddress;
  private final Instance<JsonWebToken> token;

  @Context RoutingContext routing;

  /** Creates the filter. */
  @Inject
  public AuditContextFilter(ClientAddress clientAddress, Instance<JsonWebToken> token) {
    this.clientAddress = clientAddress;
    this.token = token;
  }

  @Override
  public void filter(ContainerRequestContext request) {
    String forwardedFor = request.getHeaderString("X-Forwarded-For");
    String peer =
        routing == null || routing.request().remoteAddress() == null
            ? null
            : routing.request().remoteAddress().hostAddress();
    AuditContext.set(
        token.get().getTokenID(), clientAddress.resolve(forwardedFor, peer), forwardedFor);
  }

  @Override
  public void filter(ContainerRequestContext request, ContainerResponseContext response) {
    AuditContext.clear();
  }
}
