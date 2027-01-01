package io.browserservice.api.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.testsupport.TestTokens;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.response.Response;
import io.smallrye.jwt.build.Jwt;
import io.smallrye.jwt.build.JwtClaimsBuilder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The same bad claims, presented to REST and to the WebSocket upgrade. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(CallerClaimsContractTest.Profile.class)
public class CallerClaimsContractTest {

  @TestHTTPResource("/v1/ws/sessions")
  URI wsUri;

  static Stream<Arguments> badClaims() {
    String missingSubject = "missing_subject_claim";
    String missingTenant = "missing_tenant_claim";
    String invalid = "invalid_claims";
    return Stream.of(
        Arguments.of("no sub", claims().claim("tenant_id", "t"), missingSubject),
        Arguments.of("blank sub", claims().subject(" ").claim("tenant_id", "t"), missingSubject),
        Arguments.of("no tenant_id", claims().subject("alice"), missingTenant),
        Arguments.of("blank tenant_id", withTenant(" "), missingTenant),
        Arguments.of("numeric tenant_id", withTenant(12345), missingTenant),
        Arguments.of("array tenant_id", withTenant(List.of("a", "b")), missingTenant),
        Arguments.of("object tenant_id", withTenant(Map.of("id", "a")), missingTenant),
        Arguments.of("colon in tenant_id", withTenant("a:b"), invalid),
        Arguments.of("non-ASCII tenant_id", withTenant("tén"), invalid),
        Arguments.of("overlong tenant_id", withTenant("t".repeat(256)), invalid),
        Arguments.of("colon in sub", claims().subject("a:b").claim("tenant_id", "t"), invalid));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("badClaims")
  void bothSurfacesRefuse(String name, JwtClaimsBuilder builder, String restCode) {
    String token = builder.sign("/privateKey.jwk");

    Response rest = given().header("Authorization", "Bearer " + token).get("/v1/sessions");

    assertThat(rest.statusCode()).isEqualTo(401);
    assertThat(rest.jsonPath().getString("error.code")).isEqualTo(restCode);
    assertThat(upgradeStatus(token)).isEqualTo(401);
  }

  private static JwtClaimsBuilder claims() {
    return Jwt.claims().issuer(TestTokens.DEFAULT_ISSUER).audience(TestTokens.DEFAULT_AUDIENCE);
  }

  private static JwtClaimsBuilder withTenant(Object tenant) {
    return claims().subject("alice").claim("tenant_id", tenant);
  }

  /** The HTTP status that refused the upgrade, or 101 when it was accepted. */
  private int upgradeStatus(String token) {
    try {
      HttpClient.newHttpClient()
          .newWebSocketBuilder()
          .subprotocols("bearer", token)
          .buildAsync(
              URI.create(wsUri.toString().replaceFirst("^http", "ws")), new WebSocket.Listener() {})
          .orTimeout(10, TimeUnit.SECONDS)
          .join()
          .abort();
      return 101;
    } catch (CompletionException e) {
      if (e.getCause() instanceof WebSocketHandshakeException refused) {
        return refused.getResponse().statusCode();
      }
      throw e;
    }
  }

  /** H2 and mocked OIDC: no external services. */
  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      return Map.ofEntries(
          Map.entry("quarkus.datasource.devservices.enabled", "false"),
          Map.entry("quarkus.datasource.db-kind", "h2"),
          Map.entry(
              "quarkus.datasource.jdbc.url",
              "jdbc:h2:mem:claims-contract;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"),
          Map.entry("quarkus.datasource.username", "sa"),
          Map.entry("quarkus.datasource.password", ""),
          Map.entry("quarkus.flyway.migrate-at-start", "false"),
          Map.entry("quarkus.hibernate-orm.database.generation", "drop-and-create"),
          Map.entry("browserservice.selenium.urls", "http://localhost:4444/wd/hub"),
          Map.entry("smallrye.jwt.sign.key.location", "/privateKey.jwk"));
    }
  }
}
