package io.browserservice.api.controller;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Sends every {@code /v1} operation of the served spec an {@code Accept} it cannot meet, then no
 * {@code Content-Type}, and fails unless the spec documents 406 and 415 on exactly the operations
 * that answer them.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class MediaTypeSpecHttpTest extends AbstractHttpTest {

  private static final Set<String> METHODS = Set.of("get", "post", "put", "patch", "delete");

  @Test
  void notAcceptableIsDocumentedWhereItIsAnswered() {
    assertDocumentedWhereAnswered(
        406, "not_acceptable", request -> request.header("Accept", "application/xml"));
  }

  @Test
  void unsupportedMediaTypeIsDocumentedWhereItIsAnswered() {
    assertDocumentedWhereAnswered(
        415, "unsupported_media_type", RequestSpecification::noContentType);
  }

  private void assertDocumentedWhereAnswered(
      int status, String code, UnaryOperator<RequestSpecification> badRequest) {
    Set<String> documented = new TreeSet<>();
    Set<String> answered = new TreeSet<>();
    operations()
        .forEach(
            (operation, responses) -> {
              if (String.valueOf(responses.get(String.valueOf(status))).contains(code)) {
                documented.add(operation);
              }
              String[] parts = operation.split(" ");
              String path = parts[1].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
              // A caller per request keeps the sweep under the rate limit.
              var response =
                  badRequest.apply(authedAs("user-" + UUID.randomUUID())).request(parts[0], path);
              if (response.statusCode() == status) {
                assertThat(response.jsonPath().getString("error.code")).isEqualTo(code);
                answered.add(operation);
              }
            });
    assertThat(answered).isNotEmpty();
    assertThat(documented).isEqualTo(answered);
  }

  /** {@code "POST /v1/sessions"} to that operation's responses. */
  private static Map<String, Map<String, Object>> operations() {
    JsonPath spec =
        new JsonPath(
            given().queryParam("format", "json").get("/v3/api-docs").then().extract().asString());
    Map<String, Map<String, Object>> operations = new LinkedHashMap<>();
    Map<String, Map<String, Map<String, Object>>> paths = spec.getMap("paths");
    paths.forEach(
        (path, item) ->
            item.forEach(
                (method, operation) -> {
                  if (METHODS.contains(method) && path.startsWith("/v1/")) {
                    @SuppressWarnings("unchecked")
                    var responses = (Map<String, Object>) operation.get("responses");
                    operations.put(
                        method.toUpperCase(java.util.Locale.ROOT) + " " + path, responses);
                  }
                }));
    return operations;
  }
}
