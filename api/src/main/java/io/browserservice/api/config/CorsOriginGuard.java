package io.browserservice.api.config;

import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Fails startup of a production build when the CORS allow-list is not an explicit list of origins.
 * Quarkus treats {@code *} as "any origin" and {@code /.../} as a regular expression; neither is
 * acceptable in production.
 */
@ApplicationScoped
public class CorsOriginGuard {

  private final Optional<List<String>> origins;

  CorsOriginGuard(
      @ConfigProperty(name = "quarkus.http.cors.origins") Optional<List<String>> origins) {
    this.origins = origins;
  }

  void onStart(@Observes StartupEvent event) {
    if (LaunchMode.current() == LaunchMode.NORMAL) {
      requireExplicit(origins.orElse(List.of()));
    }
  }

  static void requireExplicit(List<String> origins) {
    for (String origin : origins) {
      String value = origin.trim();
      if (value.contains("*") || value.startsWith("/")) {
        throw new IllegalStateException(
            "CORS_ALLOWED_ORIGINS must list exact origins, not wildcard or regex: " + value);
      }
    }
  }
}
