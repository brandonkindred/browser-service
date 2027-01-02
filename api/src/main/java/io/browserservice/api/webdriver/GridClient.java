package io.browserservice.api.webdriver;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.UpstreamUnavailableException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Talks W3C WebDriver to a Selenium Grid: sends requests with the grid's credentials and the
 * configured timeouts, and reads the grid's responses.
 */
final class GridClient {

  private static final Logger log = LoggerFactory.getLogger(GridClient.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final HttpClient httpClient;
  private final Duration readTimeout;
  private final SeleniumCredentials credentials;

  GridClient(EngineProperties.SeleniumProps selenium, SeleniumCredentials credentials) {
    this.credentials = credentials;
    this.httpClient =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(selenium.connectTimeoutMs()))
            .build();
    this.readTimeout = Duration.ofMillis(selenium.readTimeoutMs());
  }

  /** A grid URL without its trailing slash, so that paths can be appended to it. */
  static String normalizeUrl(String url) {
    if (url.endsWith("/")) {
      return url.substring(0, url.length() - 1);
    }
    return url;
  }

  /**
   * Sends a request to the grid and returns its answer, whatever the status.
   *
   * @throws UpstreamUnavailableException if the grid gives no answer
   */
  ProxyResponse send(String gridUrl, String method, String path, byte[] body) {
    URI uri = URI.create(gridUrl + path);
    HttpRequest.Builder reqBuilder =
        HttpRequest.newBuilder()
            .uri(uri)
            .timeout(readTimeout)
            .header("Content-Type", "application/json");

    HttpRequest.BodyPublisher bodyPublisher =
        (body != null && body.length > 0)
            ? HttpRequest.BodyPublishers.ofByteArray(body)
            : HttpRequest.BodyPublishers.noBody();

    credentials.authorizationFor(uri).ifPresent(value -> reqBuilder.header("Authorization", value));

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

  /**
   * The session ID in a create-session response, or null if there is none. The W3C spec defines the
   * response as {@code {"value": {"sessionId": "...", "capabilities": {...}}}}.
   */
  static String sessionId(byte[] responseBody) {
    if (responseBody == null || responseBody.length == 0) {
      return null;
    }
    try {
      return MAPPER.readTree(responseBody).path("value").path("sessionId").textValue();
    } catch (IOException e) {
      log.warn("failed to parse session creation response: {}", e.getMessage());
      return null;
    }
  }

  /** The browser name in a create-session response, or an empty string if there is none. */
  static String browserName(byte[] responseBody) {
    return value(responseBody).path("capabilities").path("browserName").asText("");
  }

  /** Whether the grid answered that it has no such session. */
  static boolean reportsInvalidSession(ProxyResponse response) {
    return response.statusCode() == 404
        && "invalid session id".equals(value(response.body()).path("error").textValue());
  }

  /** Whether the grid answered with an empty list of window handles. */
  static boolean reportsNoWindows(ProxyResponse response) {
    JsonNode handles = value(response.body());
    return response.statusCode() == 200 && handles.isArray() && handles.isEmpty();
  }

  private static JsonNode value(byte[] responseBody) {
    try {
      return MAPPER.readTree(responseBody).path("value");
    } catch (IOException e) {
      return MissingNode.getInstance();
    }
  }
}
