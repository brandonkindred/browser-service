package io.browserservice.api.openapi;

import static io.browserservice.api.openapi.OpenApiDocuments.HTTP_METHODS;
import static io.browserservice.api.openapi.OpenApiDocuments.asMap;
import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.config.OpenApiConfig;
import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Guards how the spec says the caller is identified, independently of the snapshot checked by
 * {@link SpecExportTest}. The caller comes from the bearer token (it replaced the {@code
 * X-Caller-Id} header), so every {@code /v1/} operation must require it and the probes must not.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class CallerIdSpecTest {

  private static final List<Object> BEARER_ONLY =
      List.of(Map.of(OpenApiConfig.BEARER_AUTH_SCHEME, List.of()));

  @Test
  void everyV1OperationRequiresBearerAuth() {
    Map<String, Object> spec = OpenApiDocuments.served();
    Map<String, Object> schemes = asMap(asMap(spec.get("components")).get("securitySchemes"));
    assertThat(asMap(schemes.get(OpenApiConfig.BEARER_AUTH_SCHEME)))
        .containsEntry("type", "http")
        .containsEntry("scheme", "bearer");

    List<String> v1Operations = operations(spec, "/v1/");
    assertThat(v1Operations).isNotEmpty();
    for (String operation : v1Operations) {
      assertThat(operation(spec, operation).get("security"))
          .as("security of %s", operation)
          .isEqualTo(BEARER_ONLY);
    }
  }

  @Test
  void healthAndReadinessProbesDoNotRequireAuth() {
    Map<String, Object> spec = OpenApiDocuments.served();
    for (String probe : List.of("/healthz", "/readyz")) {
      List<String> operations = operations(spec, probe);
      assertThat(operations).as("operations on %s", probe).isNotEmpty();
      for (String operation : operations) {
        assertThat(operation(spec, operation)).as(operation).doesNotContainKey("security");
      }
    }
  }

  @Test
  void noOperationDeclaresTheRetiredCallerIdHeader() {
    assertThat(OpenApiDocuments.toYaml(OpenApiDocuments.served()))
        .doesNotContain("name: X-Caller-Id");
  }

  /** Operations as {@code "method path"} for every path starting with {@code prefix}. */
  private static List<String> operations(Map<String, Object> spec, String prefix) {
    List<String> found = new ArrayList<>();
    asMap(spec.get("paths"))
        .forEach(
            (path, item) -> {
              if (path.startsWith(prefix)) {
                asMap(item).keySet().stream()
                    .filter(HTTP_METHODS::contains)
                    .forEach(method -> found.add(method + " " + path));
              }
            });
    return found;
  }

  private static Map<String, Object> operation(Map<String, Object> spec, String operation) {
    String[] parts = operation.split(" ", 2);
    return asMap(asMap(asMap(spec.get("paths")).get(parts[1])).get(parts[0]));
  }
}
