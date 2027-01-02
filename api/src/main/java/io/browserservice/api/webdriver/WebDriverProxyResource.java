package io.browserservice.api.webdriver;

import io.browserservice.api.audit.AuditOutcome;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.SessionAudit;
import io.browserservice.api.audit.WebDriverAudit;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.session.CallerId;
import jakarta.inject.Inject;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Optional;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

/**
 * W3C WebDriver protocol proxy. Clients point their {@code RemoteWebDriver} at this endpoint (e.g.
 * {@code http://host:8080/wd/hub}) just like they would BrowserStack or Sauce Labs. The service
 * authenticates via API key, enforces session ownership and quotas, then proxies the WebDriver
 * commands to the underlying Selenium Grid.
 *
 * <p>Usage from a client (Basic Auth — most Selenium-native approach):
 *
 * <pre>{@code
 * ChromeOptions options = new ChromeOptions();
 * RemoteWebDriver driver = new RemoteWebDriver(
 *     new URL("http://user:your-api-key@browser-service:8080/wd/hub"), options);
 * driver.get("http://example.com");
 * }</pre>
 *
 * <p>Or using Selenium 4 ClientConfig:
 *
 * <pre>{@code
 * ClientConfig config = ClientConfig.defaultConfig()
 *     .baseUrl(new URL("http://browser-service:8080/wd/hub"))
 *     .authenticateAs(new UsernameAndPassword("user", "your-api-key"));
 * RemoteWebDriver driver = RemoteWebDriver.builder()
 *     .config(config)
 *     .oneOf(new ChromeOptions())
 *     .build();
 * }</pre>
 */
@Path("/wd/hub")
@Tag(name = "WebDriver", description = "W3C WebDriver protocol proxy")
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
public class WebDriverProxyResource {

  @Inject WebDriverProxyService proxyService;

  @Inject SessionAudit audit;

  @Inject WebDriverAudit commands;

  @Context ContainerRequestContext requestContext;

  /** Creates a new browser session on the Selenium Grid via the W3C WebDriver protocol. */
  @POST
  @Path("/session")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Create a new WebDriver session", operationId = "wdCreateSession")
  public Response createSession(byte[] body) {
    ProxyResponse resp = createAudited(body);
    return toJaxrsResponse(resp);
  }

  /** Terminates a WebDriver session on the grid and removes it from tracking. */
  @DELETE
  @Path("/session/{sessionId}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Delete a WebDriver session", operationId = "wdDeleteSession")
  public Response deleteSession(@PathParam("sessionId") String sessionId) {
    ProxyResponse resp = forwardAudited("DELETE", sessionId, null, null);
    return toJaxrsResponse(resp);
  }

  /** Proxies a GET command to the session (e.g. get current URL, screenshot). */
  @GET
  @Path("/session/{sessionId}/{subPath: .+}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(hidden = true)
  public Response getSessionCommand(
      @PathParam("sessionId") String sessionId, @PathParam("subPath") String subPath) {
    ProxyResponse resp = forwardAudited("GET", sessionId, subPath, null);
    return toJaxrsResponse(resp);
  }

  /** Proxies a POST command to the session (e.g. navigate, execute script). */
  @POST
  @Path("/session/{sessionId}/{subPath: .+}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(hidden = true)
  public Response postSessionCommand(
      @PathParam("sessionId") String sessionId, @PathParam("subPath") String subPath, byte[] body) {
    ProxyResponse resp = forwardAudited("POST", sessionId, subPath, body);
    return toJaxrsResponse(resp);
  }

  /** Proxies a DELETE sub-command to the session. */
  @DELETE
  @Path("/session/{sessionId}/{subPath: .+}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(hidden = true)
  public Response deleteSessionCommand(
      @PathParam("sessionId") String sessionId, @PathParam("subPath") String subPath) {
    ProxyResponse resp = forwardAudited("DELETE", sessionId, subPath, null);
    return toJaxrsResponse(resp);
  }

  /** Returns session capabilities and status. */
  @GET
  @Path("/session/{sessionId}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(hidden = true)
  public Response getSession(@PathParam("sessionId") String sessionId) {
    ProxyResponse resp = proxyService.forward("GET", sessionId, null, null, caller());
    return toJaxrsResponse(resp);
  }

  /** Returns the grid's readiness status. */
  @GET
  @Path("/status")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Get grid status", operationId = "wdGetStatus")
  public Response getStatus() {
    ProxyResponse resp = proxyService.forwardStatus();
    return toJaxrsResponse(resp);
  }

  // Any failure is recorded and rethrown unchanged.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private ProxyResponse createAudited(byte[] body) {
    CallerId caller = caller();
    ProxyResponse response;
    try {
      response = proxyService.createSession(body, caller);
    } catch (RuntimeException e) {
      recordCreate(AuditOutcome.FAILURE, caller, null, e.getClass().getSimpleName());
      throw e;
    }
    boolean created = response.statusCode() < 300;
    recordCreate(
        created ? AuditOutcome.SUCCESS : AuditOutcome.FAILURE,
        caller,
        created ? WebDriverProxyService.extractSessionId(response.body()) : null,
        created ? null : "http_" + response.statusCode());
    return response;
  }

  private void recordCreate(
      AuditOutcome outcome, CallerId caller, String sessionId, String reason) {
    audit.record(AuditType.CREATE, "wd.session.create", outcome, caller, sessionId, null, reason);
  }

  private ProxyResponse forwardAudited(
      String method, String sessionId, String subPath, byte[] body) {
    CallerId caller = caller();
    // Spellings such as url/ navigate too, so they are audited as the same command.
    Optional<WebDriverAudit.Command> command =
        commands.classify(method, NavigateCommand.matches(method, subPath) ? "url" : subPath);
    if (command.isEmpty()) {
      return proxyService.forward(method, sessionId, subPath, body, caller);
    }
    // Looked up before forwarding: a DELETE removes the session. Only the owner's events may read
    // or change the URL it remembers.
    WebDriverSession session =
        proxyService.findSession(sessionId).filter(s -> s.owner().equals(caller)).orElse(null);
    // Audited commands of a session run one at a time. Closing does not wait for them.
    if (session == null || command.get().type() == AuditType.CLOSE) {
      return forwardAndRecord(command.get(), session, method, sessionId, subPath, body);
    }
    session.auditLock().lock();
    try {
      return forwardAndRecord(command.get(), session, method, sessionId, subPath, body);
    } finally {
      session.auditLock().unlock();
    }
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private ProxyResponse forwardAndRecord(
      WebDriverAudit.Command command,
      WebDriverSession session,
      String method,
      String sessionId,
      String subPath,
      byte[] body) {
    CallerId caller = caller();
    boolean navigation = NavigateCommand.matches(method, subPath);
    String url =
        navigation
            ? NavigateCommand.url(body)
            : session == null ? null : proxyService.auditUrl(session);
    ProxyResponse response;
    try {
      response = proxyService.forward(method, sessionId, subPath, body, caller);
    } catch (SessionForbiddenException e) {
      record(command, AuditOutcome.DENIED, caller, sessionId, url, "SessionForbidden");
      throw e;
    } catch (SsrfBlockedException e) {
      // The same reason as /v1 records.
      record(command, AuditOutcome.BLOCKED, caller, sessionId, url, e.reason().name());
      throw e;
    } catch (RuntimeException e) {
      String reason = e.getClass().getSimpleName();
      record(command, AuditOutcome.FAILURE, caller, sessionId, url, reason);
      throw e;
    }
    // The service records the close, once, when it removes the session.
    if (command.type() == AuditType.CLOSE
        && WebDriverProxyService.confirmsDelete(response.statusCode())) {
      return response;
    }
    boolean ok = response.statusCode() < 400;
    if (ok && navigation && session != null) {
      proxyService.auditUrl(session, url);
    }
    record(
        command,
        ok ? AuditOutcome.SUCCESS : AuditOutcome.FAILURE,
        caller,
        sessionId,
        url,
        ok ? null : "http_" + response.statusCode());
    return response;
  }

  private void record(
      WebDriverAudit.Command command,
      AuditOutcome outcome,
      CallerId caller,
      String sessionId,
      String url,
      String reason) {
    audit.record(command.type(), command.action(), outcome, caller, sessionId, url, reason);
  }

  private CallerId caller() {
    return WebDriverCallerHolder.get(requestContext);
  }

  private static Response toJaxrsResponse(ProxyResponse proxy) {
    return Response.status(proxy.statusCode())
        .entity(proxy.body())
        .type(proxy.contentType())
        .build();
  }
}
