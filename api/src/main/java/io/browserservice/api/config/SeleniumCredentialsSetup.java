package io.browserservice.api.config;

import com.looksee.browser.config.SeleniumCredentials;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import java.util.Arrays;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Pairs {@code SELENIUM_GRID_TOKENS} (comma-separated, same order as the grid URLs) with the
 * configured Selenium hubs. Startup fails if the two lists differ in length, because the {@link
 * EngineConfig} startup observer needs these credentials.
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

  @Produces
  @Singleton
  SeleniumCredentials seleniumCredentials() {
    return new SeleniumCredentials(split(urls), split(tokens.orElse("")));
  }

  private static String[] split(String commaSeparated) {
    return Arrays.stream(commaSeparated.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .toArray(String[]::new);
  }
}
