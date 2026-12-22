package io.browserservice.api.config;

import com.looksee.browser.config.SeleniumCredentials;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.Arrays;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Pairs {@code SELENIUM_GRID_TOKENS} (comma-separated, same order as the grid URLs) with the
 * configured Selenium hubs. Startup fails if the two lists differ in length.
 */
@ApplicationScoped
public class SeleniumCredentialsSetup {

  private final String urls;
  private final Optional<String> tokens;

  SeleniumCredentialsSetup(
      @ConfigProperty(
              name = "browserservice.selenium.urls",
              defaultValue = "http://localhost:4444/wd/hub")
          String urls,
      @ConfigProperty(name = "SELENIUM_GRID_TOKENS") Optional<String> tokens) {
    this.urls = urls;
    this.tokens = tokens;
  }

  void onStart(@Observes StartupEvent event) {
    SeleniumCredentials.configure(split(urls), split(tokens.orElse("")));
  }

  private static String[] split(String commaSeparated) {
    return Arrays.stream(commaSeparated.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .toArray(String[]::new);
  }
}
