package io.browserservice.api.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.looksee.browser.GridConnector;
import com.looksee.browser.config.BrowserStackProperties;
import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.config.EngineConfig;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.webdriver.WebDriverProxyService;
import io.browserservice.api.ws.CommandDispatcher;
import io.browserservice.api.ws.WsSessionConnections;
import io.browserservice.api.ws.push.EventBroadcaster;
import io.browserservice.api.ws.push.WatcherCoordinator;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Singleton;
import java.lang.annotation.Annotation;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Boots the application on H2, without Docker, and checks that each bean outside the controllers,
 * services and session packages resolves to one instance with the intended scope. See {@code
 * SingleInstanceBeansTest} for the service and session beans.
 */
@QuarkusTest
@TestProfile(WiringSmokeTest.WiringProfile.class)
class WiringSmokeTest {

  static Stream<Arguments> beans() {
    return Stream.of(
        // Proxied, so that it is only created when its startup observer is called.
        Arguments.of(EngineConfig.class, ApplicationScoped.class),
        Arguments.of(EngineProperties.class, Singleton.class),
        Arguments.of(BrowserStackProperties.class, Singleton.class),
        Arguments.of(SeleniumCredentials.class, Singleton.class),
        Arguments.of(GridConnector.class, Singleton.class),
        Arguments.of(BrowserSessionTracker.class, Singleton.class),
        Arguments.of(NavigationPolicy.class, Singleton.class),
        Arguments.of(UrlSafetyValidator.class, Singleton.class),
        Arguments.of(WebDriverProxyService.class, Singleton.class),
        Arguments.of(CommandDispatcher.class, Singleton.class),
        Arguments.of(WsSessionConnections.class, Singleton.class),
        Arguments.of(EventBroadcaster.class, Singleton.class),
        Arguments.of(WatcherCoordinator.class, Singleton.class));
  }

  @ParameterizedTest
  @MethodSource("beans")
  void resolvesToOneInstance(Class<?> type, Class<? extends Annotation> scope) {
    assertThat(Arc.container().listAll(type)).hasSize(1);
    try (InstanceHandle<?> first = Arc.container().instance(type);
        InstanceHandle<?> second = Arc.container().instance(type)) {
      assertThat(first.getBean().getScope()).isEqualTo(scope);
      assertThat(first.get()).isSameAs(second.get());
    }
  }

  @Test
  void resolvesTheWebSocketExecutorsByName() {
    assertThat(named("webSocketScheduler")).isInstanceOf(ScheduledExecutorService.class);
    assertThat(named("webSocketCommandPool")).isNotNull();
    assertThat(named("webSocketWatcherPool")).isInstanceOf(ThreadPoolExecutor.class);
  }

  private static Object named(String name) {
    return Arc.container().instance(name).get();
  }

  public static class WiringProfile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      // The browserservice keys are removed settings, which a deployment may still set.
      return Map.ofEntries(
          Map.entry("quarkus.datasource.devservices.enabled", "false"),
          Map.entry("quarkus.datasource.db-kind", "h2"),
          Map.entry(
              "quarkus.datasource.jdbc.url",
              "jdbc:h2:mem:wiring-smoke;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"),
          Map.entry("quarkus.datasource.username", "sa"),
          Map.entry("quarkus.datasource.password", ""),
          Map.entry("quarkus.flyway.migrate-at-start", "false"),
          Map.entry("quarkus.hibernate-orm.database.generation", "drop-and-create"),
          Map.entry("browserservice.selenium.max-retries", "removed"),
          Map.entry("browserservice.selenium.implicit-wait-enabled", "removed"),
          Map.entry("browserservice.selenium.implicit-wait-seconds", "removed"),
          Map.entry("browserservice.appium.max-retries", "removed"),
          Map.entry("browserservice.appium.platform", "removed"),
          Map.entry("browserservice.appium.device-name", "removed"),
          Map.entry("browserservice.web-socket.path", "removed"),
          Map.entry("browserservice.web-socket.watcher-lock-timeout-ms", "removed"));
    }
  }
}
