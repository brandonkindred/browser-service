package io.browserservice.api.service;

import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.HubStatus;
import io.browserservice.api.dto.ReadinessResponse;
import jakarta.inject.Singleton;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class ReadinessService {

  private static final Logger log = LoggerFactory.getLogger(ReadinessService.class);
  private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

  private final EngineProperties props;
  private final HttpClient http;
  private final SeleniumCredentials credentials;

  public ReadinessService(EngineProperties props, SeleniumCredentials credentials) {
    this.props = props;
    this.credentials = credentials;
    this.http = HttpClient.newBuilder().connectTimeout(PROBE_TIMEOUT).build();
  }

  public ReadinessResponse probe() {
    List<HubStatus> seleniumHubs = probeAll(props.selenium().urls(), "/status");
    List<HubStatus> appiumServers = probeAll(props.appium().urls(), "/status");

    boolean seleniumReady =
        !seleniumHubs.isEmpty() && seleniumHubs.stream().anyMatch(HubStatus::reachable);
    boolean appiumConfigured = !appiumServers.isEmpty();
    boolean appiumReady =
        !appiumConfigured || appiumServers.stream().anyMatch(HubStatus::reachable);

    String status = seleniumReady && appiumReady ? "ready" : "degraded";
    return new ReadinessResponse(status, seleniumHubs, appiumServers);
  }

  private List<HubStatus> probeAll(String commaSeparated, String statusPath) {
    if (commaSeparated == null || commaSeparated.isBlank()) {
      return List.of();
    }
    List<HubStatus> results = new ArrayList<>();
    for (String raw :
        Arrays.stream(commaSeparated.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .toList()) {
      results.add(new HubStatus(raw, probeOne(raw, statusPath)));
    }
    return results;
  }

  private boolean probeOne(String baseUrl, String statusPath) {
    try {
      URI uri =
          URI.create(
              baseUrl.endsWith("/")
                  ? baseUrl.substring(0, baseUrl.length() - 1) + statusPath
                  : baseUrl + statusPath);
      HttpRequest.Builder req = HttpRequest.newBuilder(uri).GET().timeout(PROBE_TIMEOUT);
      Optional<String> authorization = credentials.authorizationFor(uri);
      authorization.ifPresent(value -> req.header("Authorization", value));
      HttpResponse<Void> resp = http.send(req.build(), HttpResponse.BodyHandlers.discarding());
      // A rejected credential means the hub is unusable, even though it answered.
      if (authorization.isPresent() && resp.statusCode() == 401) {
        return false;
      }
      return resp.statusCode() >= 200 && resp.statusCode() < 500;
    } catch (Exception e) {
      log.debug("readiness probe failed for {}: {}", baseUrl, e.toString());
      return false;
    }
  }
}
