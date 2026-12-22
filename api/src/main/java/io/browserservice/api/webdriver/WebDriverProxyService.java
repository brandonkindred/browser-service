package io.browserservice.api.webdriver;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.audit.AuditOutcome;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.SessionAudit;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionRegistry;
import io.quarkus.scheduler.Scheduled;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Proxies W3C WebDriver protocol requests to the underlying Selenium Grid. Tracks sessions by
 * mapping the grid's WebDriver session ID to the caller who created it, enforcing auth and quotas.
 */
@Service
public class WebDriverProxyService {

  private static final Logger log = LoggerFactory.getLogger(WebDriverProxyService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final String[] gridBaseUrls;
  private final HttpClient httpClient;
  private final ConcurrentMap<String, WebDriverSession> wdSessions = new ConcurrentHashMap<>();
  private final Runnable acquirePermit;
  private final Runnable releasePermit;
  private final Duration readTimeout;
  private final Duration sessionIdleTtl;
  private final AtomicInteger urlIndex = new AtomicInteger();

  // Field injection, so tests can build the service without one.
  @Inject SessionAudit audit;

  private final CapabilityGuard capabilityGuard = new CapabilityGuard();

  /** Constructs the proxy service from configuration and the shared session registry. */
  public WebDriverProxyService(EngineProperties props, SessionRegistry sessionRegistry) {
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
    this.acquirePermit = sessionRegistry::acquirePermit;
    this.releasePermit = sessionRegistry::releasePermit;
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
    acquirePermit.run();

    boolean shouldRelease = true;
    try {
      String selectedUrl = selectGridUrl();
      ProxyResponse response = forwardToUrl(selectedUrl, "POST", "/session", checked);

      if (response.statusCode() >= 200 && response.statusCode() < 300) {
        String wdSessionId = extractSessionId(response.body());
        if (wdSessionId != null) {
          WebDriverSession wdSession = new WebDriverSession(wdSessionId, caller, selectedUrl);
          wdSessions.put(wdSessionId, wdSession);
          shouldRelease = false;
          log.info(
              "WebDriver session created: wdSessionId={} caller={}", wdSessionId, caller.value());
        } else {
          log.error("grid returned 2xx but no sessionId could be extracted from response");
          throw new UpstreamUnavailableException(
              "grid returned success but response is missing sessionId");
        }
      }

      return response;
    } finally {
      if (shouldRelease) {
        releasePermit.run();
      }
    }
  }

  /** Forwards a WebDriver command to the grid after verifying session ownership. */
  public ProxyResponse forward(
      String method, String wdSessionId, String subPath, byte[] body, CallerId caller) {
    WebDriverSession session = requireSessionOwner(wdSessionId, caller);
    session.touch();

    String path = "/session/" + wdSessionId;
    if (subPath != null && !subPath.isEmpty()) {
      if (subPath.contains("..")) {
        throw new io.browserservice.api.error.ValidationFailedException(
            "subPath must not contain path traversal segments");
      }
      path = path + "/" + subPath;
    }

    ProxyResponse response = forwardToUrl(session.gridUrl(), method, path, body);

    if ("DELETE".equalsIgnoreCase(method) && (subPath == null || subPath.isEmpty())) {
      if (response.statusCode() < 500) {
        if (wdSessions.remove(wdSessionId) != null) {
          releasePermit.run();
        }
        log.info("WebDriver session deleted: wdSessionId={}", wdSessionId);
      } else {
        log.warn(
            "grid returned {} for DELETE session; keeping local tracking: wdSessionId={}",
            response.statusCode(),
            session.webdriverSessionId());
      }
    }

    return response;
  }

  /** Forwards the grid status request (no auth required for this endpoint). */
  public ProxyResponse forwardStatus() {
    return forwardToUrl(selectGridUrl(), "GET", "/status", null);
  }

  /** Looks up a tracked WebDriver session by its grid session ID. */
  public Optional<WebDriverSession> findSession(String wdSessionId) {
    return Optional.ofNullable(wdSessions.get(wdSessionId));
  }

  /** Removes a tracked session without forwarding a delete to the grid. */
  public void removeSession(String wdSessionId) {
    if (wdSessions.remove(wdSessionId) != null) {
      releasePermit.run();
    }
  }

  /**
   * Periodically removes tracked sessions that have been idle longer than the configured idle TTL.
   * Atomically removes the local entry first to prevent commands racing against the grid DELETE,
   * then issues the upstream DELETE. On grid failure the entry is re-inserted for retry. Active
   * sessions are kept alive by the {@link WebDriverSession#touch()} call in {@link #forward}.
   */
  @Scheduled(every = "30s")
  void reapStaleSessions() {
    Instant cutoff = Instant.now().minus(sessionIdleTtl);
    for (var entry : wdSessions.entrySet()) {
      WebDriverSession session = entry.getValue();
      Instant snapshot = session.lastUsedAt();
      if (!snapshot.isBefore(cutoff)) {
        continue;
      }
      if (!snapshot.equals(session.lastUsedAt())) {
        continue;
      }
      if (!wdSessions.remove(entry.getKey(), session)) {
        continue;
      }
      if (deleteGridSession(session)) {
        releasePermit.run();
        recordExpiry(session);
        log.info("reaped idle WebDriver session: wdSessionId={}", entry.getKey());
      } else {
        wdSessions.put(entry.getKey(), session);
        log.warn(
            "grid delete failed for idle session; re-inserted for retry: wdSessionId={}",
            entry.getKey());
      }
    }
  }

  private void recordExpiry(WebDriverSession session) {
    if (audit != null) {
      audit.record(
          AuditType.CLOSE,
          "wd.session.expire",
          AuditOutcome.SUCCESS,
          session.owner(),
          session.webdriverSessionId(),
          session.auditUrl(),
          null);
    }
  }

  private boolean deleteGridSession(WebDriverSession session) {
    try {
      ProxyResponse resp =
          forwardToUrl(
              session.gridUrl(), "DELETE", "/session/" + session.webdriverSessionId(), null);
      if (resp.statusCode() >= 500) {
        log.warn(
            "grid returned {} for DELETE during reap: wdSessionId={}",
            resp.statusCode(),
            session.webdriverSessionId());
        return false;
      }
      return true;
    } catch (UpstreamUnavailableException e) {
      log.warn(
          "failed to delete grid session during reap: wdSessionId={} error={}",
          session.webdriverSessionId(),
          e.getMessage());
      return false;
    }
  }

  private WebDriverSession requireSessionOwner(String wdSessionId, CallerId caller) {
    WebDriverSession session = wdSessions.get(wdSessionId);
    if (session == null) {
      throw new SessionNotFoundException(
          UUID.nameUUIDFromBytes(wdSessionId.getBytes(StandardCharsets.UTF_8)));
    }
    if (!session.owner().equals(caller)) {
      throw new io.browserservice.api.error.SessionForbiddenException(
          UUID.nameUUIDFromBytes(wdSessionId.getBytes(StandardCharsets.UTF_8)));
    }
    return session;
  }

  private String selectGridUrl() {
    return gridBaseUrls[Math.floorMod(urlIndex.getAndIncrement(), gridBaseUrls.length)];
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

    SeleniumCredentials.authorizationFor(URI.create(url))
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
