package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionReaper;
import io.browserservice.api.session.SessionRegistry;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Singleton;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The service and session beans hold state (sessions, permits, caches, breakers, meters), so each
 * type must resolve to exactly one application-wide instance.
 */
@QuarkusTest
@TestProfile(SeleniumGuardTest.NoDbProfile.class)
class SingleInstanceBeansTest {

  @ParameterizedTest
  @ValueSource(
      classes = {
        AlertService.class,
        BrowserOperationsService.class,
        CaptureService.class,
        ElementOperationsService.class,
        ReadinessService.class,
        ScreenshotRenderer.class,
        SeleniumGuard.class,
        SessionExecutor.class,
        SessionService.class,
        CaptureScreenshotCache.class,
        DriverFactory.class,
        SessionLocks.class,
        SessionReaper.class,
        SessionRegistry.class
      })
  void resolvesToOneInstance(Class<?> type) {
    assertThat(Arc.container().listAll(type)).hasSize(1);
    try (InstanceHandle<?> first = Arc.container().instance(type);
        InstanceHandle<?> second = Arc.container().instance(type)) {
      assertThat(first.getBean().getScope()).isIn(Singleton.class, ApplicationScoped.class);
      assertThat(first.get()).isSameAs(second.get());
    }
  }
}
