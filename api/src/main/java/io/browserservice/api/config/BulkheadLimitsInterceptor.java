package io.browserservice.api.config;

import io.smallrye.config.ConfigSourceInterceptor;
import io.smallrye.config.ConfigSourceInterceptorContext;
import io.smallrye.config.ConfigValue;
import java.util.Map;

/**
 * Rejects an invalid bulkhead limit as it is read. SmallRye Fault Tolerance validates the
 * {@code @Bulkhead} overrides during startup, before any application code runs, and reports the
 * annotation key; checking here names the setting the operator actually set.
 */
public class BulkheadLimitsInterceptor implements ConfigSourceInterceptor {

  private static final long serialVersionUID = 1L;

  private static final String GUARD = "io.browserservice.api.service.SeleniumGuard/";

  /** The override keys SmallRye reads, mapped to the settings that feed them. */
  private static final Map<String, String> SETTINGS =
      Map.of(
          GUARD + "execute/Bulkhead/value",
          "browserservice.bulkhead.interactive-limit",
          GUARD + "executeCapture/Bulkhead/value",
          "browserservice.bulkhead.capture-limit",
          GUARD + "executeProxy/Bulkhead/value",
          "browserservice.bulkhead.proxy-limit");

  @Override
  public ConfigValue getValue(ConfigSourceInterceptorContext context, String name) {
    ConfigValue value = context.proceed(name);
    String setting = SETTINGS.get(name);
    // Quarkus also reads the key with expression expansion off, to record the raw value.
    if (setting != null
        && value != null
        && value.getValue() != null
        && !value.getValue().startsWith("${")) {
      validate(setting, value.getValue());
    }
    return value;
  }

  static void validate(String key, String value) {
    int limit;
    try {
      limit = Integer.parseInt(value.trim());
    } catch (NumberFormatException e) {
      limit = 0;
    }
    if (limit < 1) {
      throw new IllegalStateException(key + " must be a positive integer, got '" + value + "'");
    }
  }
}
