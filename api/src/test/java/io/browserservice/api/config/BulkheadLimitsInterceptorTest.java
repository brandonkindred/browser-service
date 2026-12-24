package io.browserservice.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BulkheadLimitsInterceptorTest {

  private static final String SETTING = "browserservice.bulkhead.interactive-limit";
  private static final String KEY =
      "io.browserservice.api.service.SeleniumGuard/execute/Bulkhead/value";

  @Test
  void acceptsPositiveInteger() {
    assertThat(config("1").getValue(KEY, Integer.class)).isEqualTo(1);
  }

  @Test
  void rejectsAnythingElseAndNamesTheSetting() {
    for (String value : new String[] {"0", "-3", "ten", "2.5"}) {
      assertThatThrownBy(() -> config(value).getValue(KEY, Integer.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(SETTING + " must be a positive integer, got '" + value + "'");
    }
  }

  /** Built with discovered interceptors, so the service registration is covered too. */
  private static SmallRyeConfig config(String value) {
    return new SmallRyeConfigBuilder()
        .addDefaultInterceptors()
        .addDiscoveredInterceptors()
        .withSources(
            new PropertiesConfigSource(
                Map.of(SETTING, value, KEY, "${" + SETTING + "}"), "test", 100))
        .build();
  }
}
