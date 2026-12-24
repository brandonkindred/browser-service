package io.browserservice.api.openapi;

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
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Guards how the spec describes caller identity: every operation under {@code /v1/} requires the
 * bearer JWT the caller is derived from, the unauthenticated probes ({@code /healthz}, {@code
 * /readyz}) do not, and no operation asks for the retired {@code X-Caller-Id} header. This checks
 * the contract directly, independent of the snapshot in {@code openapi/generated.yaml} maintained
 * by {@link SpecExportTest}.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class CallerIdSpecTest {

  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace");

  private static final List<Map<String, List<String>>> BEARER_ONLY =
      List.of(Map.of(OpenApiConfig.BEARER_AUTH_SCHEME, List.of()));

  @Test
  void everyV1OperationRequiresBearerAuth() {
    List<Map.Entry<String, Map<String, Object>>> v1 =
        operations().stream().filter(op -> op.getKey().contains(" /v1/")).toList();

    assertThat(v1).as("/v1/ operations").isNotEmpty();
    v1.forEach(
        op -> assertThat(op.getValue().get("security")).as(op.getKey()).isEqualTo(BEARER_ONLY));
  }

  @Test
  void healthAndReadinessProbesDoNotRequireAuth() {
    List<Map.Entry<String, Map<String, Object>>> probes =
        operations().stream()
            .filter(op -> op.getKey().endsWith(" /healthz") || op.getKey().endsWith(" /readyz"))
            .toList();

    assertThat(probes).as("probe operations").hasSize(2);
    probes.forEach(op -> assertThat(op.getValue()).as(op.getKey()).doesNotContainKey("security"));
    assertThat(spec()).doesNotContainKey("security");
  }

  @Test
  void noOperationDeclaresTheRetiredCallerIdHeader() {
    operations()
        .forEach(
            op ->
                assertThat(String.valueOf(op.getValue().get("parameters")))
                    .as(op.getKey())
                    .doesNotContainIgnoringCase("X-Caller-Id"));
  }

  /** Every operation in the served spec, keyed by {@code "<method> <path>"}. */
  @SuppressWarnings("unchecked")
  private static List<Map.Entry<String, Map<String, Object>>> operations() {
    Map<String, Map<String, Object>> paths = (Map<String, Map<String, Object>>) spec().get("paths");
    List<Map.Entry<String, Map<String, Object>>> operations = new ArrayList<>();
    paths.forEach(
        (path, item) ->
            item.forEach(
                (method, operation) -> {
                  if (HTTP_METHODS.contains(method)) {
                    operations.add(Map.entry(method + " " + path, (Map<String, Object>) operation));
                  }
                }));
    return operations;
  }

  private static Map<String, Object> spec() {
    return new Yaml().load(SpecExportTest.fetchSpec());
  }
}
