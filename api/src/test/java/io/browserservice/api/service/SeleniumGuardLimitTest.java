package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.junit.jupiter.api.Test;

/** Configured limits reach the {@link SeleniumGuard} bulkheads. */
@QuarkusTest
@TestProfile(SeleniumGuardLimitTest.SmallLimits.class)
class SeleniumGuardLimitTest {

  @Inject SeleniumGuard guard;

  @Test
  void interactiveLimitIsTheConfiguredOne() throws Exception {
    assertLimit(2, guard::execute);
  }

  @Test
  void captureLimitIsTheConfiguredOne() throws Exception {
    assertLimit(1, guard::executeCapture);
  }

  @Test
  void proxyLimitIsTheConfiguredOne() throws Exception {
    assertLimit(3, guard::executeProxy);
  }

  private static void assertLimit(int limit, Function<Supplier<String>, String> call)
      throws Exception {
    CountDownLatch running = new CountDownLatch(limit);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(limit);
    try {
      for (int i = 0; i < limit; i++) {
        pool.submit(
            () ->
                call.apply(
                    () -> {
                      running.countDown();
                      try {
                        release.await(10, TimeUnit.SECONDS);
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                      return "held";
                    }));
      }
      assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();

      assertThatThrownBy(() -> call.apply(() -> "over")).isInstanceOf(BulkheadException.class);
    } finally {
      release.countDown();
      pool.shutdown();
      assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    }
  }

  public static class SmallLimits extends SeleniumGuardTest.NoDbProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      Map<String, String> overrides = new HashMap<>(super.getConfigOverrides());
      overrides.put("browserservice.bulkhead.interactive-limit", "2");
      overrides.put("browserservice.bulkhead.capture-limit", "1");
      overrides.put("browserservice.bulkhead.proxy-limit", "3");
      return overrides;
    }
  }
}
