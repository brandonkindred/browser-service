package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.service.SeleniumGuard;
import io.browserservice.api.service.SeleniumGuardTest;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.faulttolerance.api.CircuitBreakerMaintenance;
import io.smallrye.faulttolerance.api.CircuitBreakerState;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Proxy commands under the container's {@link SeleniumGuard}, so that the breaker is real. */
@QuarkusTest
@TestProfile(SeleniumGuardTest.NoDbProfile.class)
class WebDriverProxyFaultToleranceTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final byte[] CAPS =
      "{\"capabilities\":{\"alwaysMatch\":{\"browserName\":\"chrome\"}}}"
          .getBytes(StandardCharsets.UTF_8);

  @Inject SeleniumGuard guard;

  @Inject CircuitBreakerMaintenance maintenance;

  private WebDriverProxyLeaseTest.Replica replica;
  private WebDriverProxyService service;

  @BeforeEach
  void setUp() throws IOException {
    maintenance.resetAll();
    replica = new WebDriverProxyLeaseTest.Replica();
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(60, 60, 2, 1000),
            new EngineProperties.SeleniumProps(replica.url(), 5000, 10000),
            null,
            null,
            null,
            null);
    SessionRegistry registry = TestSessions.registry(props);
    service =
        new WebDriverProxyService(
            props,
            registry,
            TestSessions.gridLauncher(
                props, registry, new GridPool(props, 2, new SimpleMeterRegistry())),
            mock(NavigationPolicy.class),
            SeleniumCredentials.none(),
            TestSessions.noEvents(),
            TestSessions.gridLifecycle(registry));
    service.guard = guard;
  }

  @AfterEach
  void tearDown() {
    replica.stop();
    maintenance.resetAll();
  }

  private String create() {
    return WebDriverProxyService.extractSessionId(service.createSession(CAPS, ALICE).body());
  }

  private int get(String id) {
    return service.forward("GET", id, "url", null, ALICE).statusCode();
  }

  // The breaker looks at the last 20 calls, so this is enough to open it.
  private void failTwentyCommands(String id) {
    for (int i = 0; i < 20; i++) {
      assertThatThrownBy(() -> get(id))
          .isInstanceOfAny(UpstreamUnavailableException.class, CircuitBreakerOpenException.class);
    }
  }

  @Test
  void webDriverErrorResponsesDoNotOpenTheBreaker() {
    final String id = create();
    replica.commandStatus = 500;

    for (int i = 0; i < 25; i++) {
      assertThat(get(id)).isEqualTo(500);
    }

    assertThat(maintenance.currentState("selenium-proxy")).isEqualTo(CircuitBreakerState.CLOSED);
  }

  @Test
  void connectionFailuresOpenOnlyTheProxyBreaker() {
    final String id = create();
    replica.stop();

    failTwentyCommands(id);

    assertThatThrownBy(() -> get(id))
        .isInstanceOfSatisfying(
            CircuitBreakerOpenException.class,
            e -> {
              ErrorMapper.Mapped mapped = ErrorMapper.map(e, null);
              assertThat(mapped.status().getStatusCode()).isEqualTo(503);
              assertThat(mapped.body().code()).isEqualTo("selenium_circuit_open");
            });
    assertThat(maintenance.currentState("selenium")).isEqualTo(CircuitBreakerState.CLOSED);
  }

  @Test
  void quitStillReachesTheGridWhileTheBreakerIsOpen() {
    final String id = create();
    replica.stop();
    failTwentyCommands(id);
    assertThat(maintenance.currentState("selenium-proxy")).isEqualTo(CircuitBreakerState.OPEN);

    // Refused by the connection, not by the breaker.
    assertThatThrownBy(() -> service.forward("DELETE", id, null, null, ALICE))
        .isInstanceOf(UpstreamUnavailableException.class);
  }
}
