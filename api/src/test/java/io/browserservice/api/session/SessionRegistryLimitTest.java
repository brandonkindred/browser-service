package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionCapExceededException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SessionRegistryLimitTest {

  private static final String THREE_REPLICAS = "http://a/wd/hub,http://b/wd/hub,http://c/wd/hub";

  @Test
  void defaultsToTheCapacityOfThePool() {
    assertThat(registry(null, 2, false).maxConcurrent()).isEqualTo(6);
  }

  @Test
  void configuredLimitCanLowerIt() {
    assertThat(registry(2, 1, false).maxConcurrent()).isEqualTo(2);
  }

  @Test
  void configuredLimitCannotRaiseIt() {
    assertThat(registry(20, 1, false).maxConcurrent()).isEqualTo(3);
  }

  @Test
  void mobileSessionsHaveTheirOwnLimit() {
    SessionRegistry registry = registry(null, 1, false);
    for (int i = 0; i < 3; i++) {
      registry.acquirePermit(BrowserType.CHROME);
    }
    assertThatThrownBy(() -> registry.acquirePermit(BrowserType.CHROME))
        .isInstanceOf(SessionCapExceededException.class);

    registry.acquirePermit(BrowserType.ANDROID);
    registry.acquirePermit(BrowserType.ANDROID);
    assertThatThrownBy(() -> registry.acquirePermit(BrowserType.ANDROID))
        .isInstanceOf(SessionCapExceededException.class);
  }

  @Test
  void browserStackDesktopsUseTheRemoteLimitButWebDriverDoesNot() {
    SessionRegistry registry = registry(1, 1, true);
    registry.acquirePermit(BrowserType.CHROME);
    registry.acquirePermit(BrowserType.CHROME);
    assertThatThrownBy(() -> registry.acquirePermit(BrowserType.CHROME))
        .isInstanceOf(SessionCapExceededException.class);

    assertThat(registry.availablePermits()).isEqualTo(1);
  }

  @Test
  void removedSessionGivesBackItsOwnKindOfPermit() {
    SessionRegistry registry = registry(null, 1, false);
    UUID id = UUID.randomUUID();
    registry.acquirePermit(BrowserType.ANDROID);
    registry.register(
        new SessionHandle(id, DriverFactory.StartedDriver.unleased(mock(MobileDevice.class))));

    registry.remove(id);

    assertThat(registry.availablePermits()).isEqualTo(3);
    registry.acquirePermit(BrowserType.ANDROID);
    registry.acquirePermit(BrowserType.ANDROID);
  }

  private static SessionRegistry registry(
      Integer configured, int replicaCapacity, boolean browserStack) {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(10, 60, configured, 1000, 2),
            new EngineProperties.SeleniumProps(THREE_REPLICAS, 1000, 1000),
            null,
            new EngineProperties.BrowserStackProps(
                browserStack,
                "http://hub.example/wd/hub",
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                true,
                false,
                false,
                1000,
                1000),
            null,
            null);
    return new SessionRegistry(
        props, new GridPool(props, replicaCapacity, new SimpleMeterRegistry()));
  }
}
