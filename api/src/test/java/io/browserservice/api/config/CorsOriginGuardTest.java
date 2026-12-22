package io.browserservice.api.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CorsOriginGuardTest {

  @Test
  void acceptsExactOriginsAndAnEmptyList() {
    assertDoesNotThrow(() -> CorsOriginGuard.requireExplicit(List.of()));
    assertDoesNotThrow(
        () ->
            CorsOriginGuard.requireExplicit(
                List.of("https://app.example.com", "http://localhost:3000")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"*", " * ", "https://*.example.com", "/https://.*/"})
  void rejectsWildcardAndRegexEntries(String origin) {
    assertThrows(
        IllegalStateException.class, () -> CorsOriginGuard.requireExplicit(List.of(origin)));
  }
}
