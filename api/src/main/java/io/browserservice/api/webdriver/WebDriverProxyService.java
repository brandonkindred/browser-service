package io.browserservice.api.webdriver;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.service.SeleniumGuard;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.ManagedSession;
import io.browserservice.api.session.ProxySessionCloser;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionEvents;
import io.browserservice.api.session.SessionKind;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRecord.ExpiryReason;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionTarget;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Proxies W3C WebDriver protocol requests to the underlying Selenium Grid. Tracks sessions by
 * mapping the grid's WebDriver session ID to the caller who created it, enforcing auth and quotas.
 *
 * <p>Open sessions are held in the {@link SessionRegistry}, as {@link WebDriverSession}s. Each
 * holds a permit and a {@link GridPool.Lease} on the replica that runs its browser. The lease is
 * given back when the create fails or the grid shows that the browser is gone, and is kept while a
 * delete is unconfirmed. Whoever removes a session once the grid confirms that publishes its {@link
 * SessionEnded}, so there is exactly one.
 */
@Singleton
public class WebDriverProxyService implements ProxySessionCloser {

  private static final Logger log = LoggerFactory.getLogger(WebDriverProxyService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final SecureRandom RANDOM = new SecureRandom();

  private final String[] gridBaseUrls;
  private final HttpClient httpClient;
  private final SessionRegistry registry;
  private final Duration readTimeout;
  private final Duration sessionIdleTtl;
  private final Duration sessionAbsoluteTtl;
  private final SessionLauncher launcher;
  private final NavigationPolicy navigationPolicy;
  private final SeleniumCredentials credentials;
  private final SessionEvents events;
  private final SessionLifecycle lifecycle;

  // Field injection, so tests can build the service without them.
  @Inject BrowserSessionTracker tracker;

  // Unguarded until injected, which only the container does.
  @Inject SeleniumGuard guard = new SeleniumGuard();

  private final CapabilityGuard capabilityGuard = new CapabilityGuard();

  /** Constructs the proxy service from configuration, the session registry and the launcher. */
  WebDriverProxyService(
      EngineProperties props,
      SessionRegistry sessionRegistry,
      SessionLauncher launcher,
      NavigationPolicy navigationPolicy,
      SeleniumCredentials credentials,
      SessionEvents events,
      SessionLifecycle lifecycle) {
    this.lifecycle = lifecycle;
    this.events = events;
    this.credentials = credentials;
    this.launcher = launcher;
    this.navigationPolicy = navigationPolicy;
    String urls = props.selenium().urls();
    this.gridBaseUrls =
        java.util.Arrays.stream(urls.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(WebDriverProxyService::normalizeGridUrl)
            .toArray(String[]::new);
    this.httpClient =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(props.selenium().connectTimeoutMs()))
            .build();
    this.readTimeout = Duration.ofMillis(props.selenium().readTimeoutMs());
    this.sessionIdleTtl = Duration.ofSeconds(props.session().idleTtlSeconds());
    this.sessionAbsoluteTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
    this.registry = sessionRegistry;
  }

  /** Validates that at least one Selenium Grid URL is configured. */
  @PostConstruct
  void validateConfig() {
    if (gridBaseUrls.length == 0) {
      throw new IllegalStateException(
          "No Selenium Grid URLs configured. Set browserservice.selenium.urls.");
    }
  }

  /** Creates a new WebDriver session on the grid and tracks it for the caller. */
  public ProxyResponse createSession(byte[] body, CallerId caller) {
    byte[] checked = capabilityGuard.sanitize(body);
    AtomicReference<SessionRecord> opened = new AtomicReference<>();
    return launcher.launchOnGrid(
        lease -> startOnGrid(lease, checked, caller, opened::set),
        // Before it can be found, so that no close gets ahead of the row or the record.
        session -> {
          record(session, "create", t -> t.recordCreate(opened.get()));
          lifecycle.openOnGrid(opened.get());
        });
  }

  // A grid error is passed on as it came, with no session to track.
  private SessionLauncher.Started<WebDriverSession, ProxyResponse> startOnGrid(
      GridPool.Lease lease, byte[] capabilities, CallerId caller, Consumer<SessionRecord> opened) {
    String gridUrl = normalizeGridUrl(lease.url());
    ProxyResponse response = forwardToUrl(gridUrl, "POST", "/session", capabilities);
    if (response.statusCode() < 200 || response.statusCode() >= 300) {
      return new SessionLauncher.Started<>(null, response);
    }
    String wdSessionId = extractSessionId(response.body());
    if (wdSessionId == null) {
      log.error("grid returned 2xx but no sessionId could be extracted from response");
      throw new UpstreamUnavailableException(
          "grid returned success but response is missing sessionId");
    }
    opened.accept(
        SessionRecord.openOnGrid(
            caller,
            new SessionTarget.Grid(wdSessionId, browserType(response.body())),
            sessionIdleTtl,
            sessionAbsoluteTtl));
    WebDriverSession session = new WebDriverSession(wdSessionId, gridUrl, lease);
    log.info("WebDriver session created: wdSessionId={} caller={}", wdSessionId, caller.value());
    return new SessionLauncher.Started<>(session, response);
  }

  /**
   * Forwards a WebDriver command to the grid after verifying session ownership. A navigate command
   * is forwarded only if the {@link NavigationPolicy} allows its URL.
   */
  public ProxyResponse forward(
      String method, String wdSessionId, String subPath, byte[] body, CallerId caller) {
    OwnedSession owned = requireSessionOwner(wdSessionId, caller);
    WebDriverSession session = owned.session();
    // The sweep may not have run yet, but no command gets past the absolute limit.
    if (owned.record().deadlines().isPastAbsoluteLimit(Instant.now())) {
      throw notFound(wdSessionId);
    }
    lifecycle.touchOnGrid(session.rowId(), Instant.now());

    String path = "/session/" + wdSessionId;
    if (subPath != null && !subPath.isEmpty()) {
      if (subPath.contains("..")) {
        throw new ValidationFailedException("subPath must not contain path traversal segments");
      }
      // The path is forwarded decoded, so these would change which command the grid runs.
      if (subPath.chars().anyMatch(c -> "?#%;\\".indexOf(c) >= 0)) {
        throw new ValidationFailedException("subPath must not contain ?, #, %, ; or \\");
      }
      path = path + "/" + subPath;
    }

    if (NavigateCommand.matches(method, subPath)) {
      checkNavigation(caller, body);
    }

    boolean quit = "DELETE".equalsIgnoreCase(method) && (subPath == null || subPath.isEmpty());
    String target = path;
    Supplier<ProxyResponse> call = () -> forwardToUrl(session.gridUrl(), method, target, body);
    // A quit always goes to the grid: it is how a browser is given back.
    ProxyResponse response = quit ? call.get() : running(session, call);

    if (quit) {
      if (confirmsDelete(response.statusCode())) {
        // Even while the reaper has it claimed: the browser is gone either way.
        String reason = response.statusCode() == 404 ? "http_404" : null;
        if (close(session, reason, null)) {
          log.info("WebDriver session deleted: wdSessionId={}", wdSessionId);
        }
      } else {
        log.warn(
            "grid returned {} for DELETE session; keeping local tracking: wdSessionId={}",
            response.statusCode(),
            session.webdriverSessionId());
      }
    } else if (endedBrowser(method, subPath, response)) {
      // The session stays tracked, so that the client's quit still reaches the grid.
      session.lease().release();
    }

    return response;
  }

  // A running command keeps the session from being reaped as idle.
  private ProxyResponse running(WebDriverSession session, Supplier<ProxyResponse> call) {
    session.commandStarted();
    try {
      return guard.executeProxy(call);
    } finally {
      session.commandFinished();
    }
  }

  private void checkNavigation(CallerId caller, byte[] body) {
    String url = NavigateCommand.url(body);
    if (url == null) {
      throw new ValidationFailedException("navigate body must be JSON with a single string url");
    }
    navigationPolicy.check(caller, url);
  }

  /** Forwards the grid status request (no auth required for this endpoint). */
  public ProxyResponse forwardStatus() {
    // Takes no lease, so that status still answers when the pool is full.
    String gridUrl = gridBaseUrls[RANDOM.nextInt(gridBaseUrls.length)];
    return forwardToUrl(gridUrl, "GET", "/status", null);
  }

  /** Looks up a tracked WebDriver session by its grid session ID. */
  public Optional<WebDriverSession> findSession(String wdSessionId) {
    return registry.find(WebDriverSession.keyFor(wdSessionId), WebDriverSession.class);
  }

  /** The tracked session with this grid session ID, if {@code caller} owns it. */
  Optional<WebDriverSession> findOwnedSession(String wdSessionId, CallerId caller) {
    return findSession(wdSessionId)
        .filter(
            session ->
                lifecycle
                    .gridRecord(session.rowId())
                    .filter(record -> record.owner().equals(caller))
                    .isPresent());
  }

  /**
   * Removes a tracked session without forwarding a delete to the grid and without an audit event.
   */
  public void removeSession(String wdSessionId) {
    if (registry.remove(WebDriverSession.keyFor(wdSessionId))) {
      lifecycle.closeOnGrid(WebDriverSession.rowId(wdSessionId));
    }
  }

  /** The last URL the session was sent to, for the audit trail; null if there is none. */
  String auditUrl(WebDriverSession session) {
    return lifecycle.gridRecord(session.rowId()).map(SessionRecord::auditUrl).orElse(null);
  }

  void auditUrl(WebDriverSession session, String url) {
    lifecycle.setGridAuditUrl(session.rowId(), url);
  }

  @Override
  public boolean expire(ManagedSession expired, ExpiryReason expiry) {
    if (!(expired instanceof WebDriverSession session)) {
      return false;
    }
    if (!deleteGridSession(session)) {
      log.warn(
          "grid delete failed for expired session; keeping it for retry: wdSessionId={} reason={}",
          session.webdriverSessionId(),
          expiry.wireValue());
      return false;
    }
    return close(session, null, expiry);
  }

  // Only once the grid has confirmed that the browser is gone. The registry lets one caller
  // through. A null expiry means that the client closed the session.
  private boolean close(WebDriverSession session, String detail, ExpiryReason expiry) {
    if (!registry.remove(session.key())) {
      return false;
    }
    SessionRecord closed = lifecycle.closeOnGrid(session.rowId()).orElse(null);
    events.publish(ended(session, closed, detail, expiry));
    return true;
  }

  // closed is the record that was removed, or null if there was none.
  private static SessionEnded ended(
      WebDriverSession session, SessionRecord closed, String detail, ExpiryReason expiry) {
    SessionEnded.Reason why = SessionEnded.Reason.CLIENT_CLOSED;
    if (expiry != null) {
      why =
          expiry == ExpiryReason.ABSOLUTE ? SessionEnded.Reason.ABSOLUTE : SessionEnded.Reason.IDLE;
    }
    SessionEnded.Details details =
        closed == null
            ? null
            : new SessionEnded.Details(
                session.webdriverSessionId(),
                closed.owner(),
                closed.target().browserName(),
                closed.auditUrl(),
                closed.expiresAt());
    return new SessionEnded(
        SessionKind.WD_HUB, session.rowId(), details, why, Instant.now(), detail);
  }

  // The record is secondary: the browser has been opened or closed whether or not it is written.
  // Caught here, outside the transaction, so that a failed commit is caught too.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private void record(
      WebDriverSession session, String event, Consumer<BrowserSessionTracker> write) {
    if (tracker == null) {
      return;
    }
    try {
      write.accept(tracker);
    } catch (RuntimeException e) {
      log.warn(
          "failed to record {} of WebDriver session: wdSessionId={} error={}",
          event,
          session.webdriverSessionId(),
          e.toString());
    }
  }

  // Cut to the width of the column.
  private static String browserType(byte[] responseBody) {
    String name = value(responseBody).path("capabilities").path("browserName").asText("");
    if (name.isBlank()) {
      return "UNKNOWN";
    }
    return name.substring(0, Math.min(name.length(), 32)).toUpperCase(Locale.ROOT);
  }

  // Anything else, such as a proxy refusing the request, leaves the browser possibly running.
  static boolean confirmsDelete(int status) {
    return status >= 200 && status < 300 || status == 404;
  }

  // W3C: closing the last window ends the session, and "invalid session id" means there is none.
  private static boolean endedBrowser(String method, String subPath, ProxyResponse response) {
    int status = response.statusCode();
    if (status == 404) {
      return "invalid session id".equals(value(response.body()).path("error").textValue());
    }
    if (status == 200 && "DELETE".equalsIgnoreCase(method) && "window".equals(subPath)) {
      JsonNode handles = value(response.body());
      return handles.isArray() && handles.isEmpty();
    }
    return false;
  }

  private static JsonNode value(byte[] responseBody) {
    try {
      return MAPPER.readTree(responseBody).path("value");
    } catch (IOException e) {
      return MissingNode.getInstance();
    }
  }

  // Any failure is reported, not thrown, so that the sweep goes on to the other sessions.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private boolean deleteGridSession(WebDriverSession session) {
    try {
      ProxyResponse resp =
          forwardToUrl(
              session.gridUrl(), "DELETE", "/session/" + session.webdriverSessionId(), null);
      if (!confirmsDelete(resp.statusCode())) {
        log.warn(
            "grid returned {} for DELETE during reap: wdSessionId={}",
            resp.statusCode(),
            session.webdriverSessionId());
        return false;
      }
      return true;
    } catch (RuntimeException e) {
      log.warn(
          "failed to delete grid session during reap: wdSessionId={} error={}",
          session.webdriverSessionId(),
          e.getMessage());
      return false;
    }
  }

  private OwnedSession requireSessionOwner(String wdSessionId, CallerId caller) {
    WebDriverSession session = findSession(wdSessionId).orElseThrow(() -> notFound(wdSessionId));
    // No record means that the session closed after it was found.
    SessionRecord record =
        lifecycle.gridRecord(session.rowId()).orElseThrow(() -> notFound(wdSessionId));
    if (!record.owner().equals(caller)) {
      throw new io.browserservice.api.error.SessionForbiddenException(
          WebDriverSession.rowId(wdSessionId));
    }
    return new OwnedSession(session, record);
  }

  private record OwnedSession(WebDriverSession session, SessionRecord record) {}

  private static SessionNotFoundException notFound(String wdSessionId) {
    return new SessionNotFoundException(WebDriverSession.rowId(wdSessionId));
  }

  private ProxyResponse forwardToUrl(String baseUrl, String method, String path, byte[] body) {
    String url = baseUrl + path;
    HttpRequest.Builder reqBuilder =
        HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(readTimeout)
            .header("Content-Type", "application/json");

    HttpRequest.BodyPublisher bodyPublisher =
        (body != null && body.length > 0)
            ? HttpRequest.BodyPublishers.ofByteArray(body)
            : HttpRequest.BodyPublishers.noBody();

    credentials
        .authorizationFor(URI.create(url))
        .ifPresent(value -> reqBuilder.header("Authorization", value));

    reqBuilder.method(method.toUpperCase(Locale.ROOT), bodyPublisher);

    try {
      HttpResponse<byte[]> response =
          httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofByteArray());
      String contentType = response.headers().firstValue("Content-Type").orElse("application/json");
      return new ProxyResponse(response.statusCode(), response.body(), contentType);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new UpstreamUnavailableException("grid request interrupted", e);
    } catch (IOException e) {
      throw new UpstreamUnavailableException("grid unreachable: " + e.getMessage(), e);
    }
  }

  private static String normalizeGridUrl(String url) {
    if (url.endsWith("/")) {
      return url.substring(0, url.length() - 1);
    }
    return url;
  }

  /**
   * Extracts the session ID from a W3C WebDriver create-session response using proper JSON parsing.
   * The W3C spec defines the response as {@code {"value": {"sessionId": "...", "capabilities":
   * {...}}}}.
   */
  static String extractSessionId(byte[] responseBody) {
    if (responseBody == null || responseBody.length == 0) {
      return null;
    }
    try {
      JsonNode root = MAPPER.readTree(responseBody);
      JsonNode value = root.path("value");
      JsonNode sessionIdNode = value.path("sessionId");
      if (sessionIdNode.isTextual()) {
        return sessionIdNode.textValue();
      }
      return null;
    } catch (IOException e) {
      log.warn("failed to parse session creation response: {}", e.getMessage());
      return null;
    }
  }
}
