package io.browserservice.api.controller;

import static org.hamcrest.Matchers.equalTo;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Request bodies must declare a {@code Content-Type}. RESTEasy Reactive answers 415 without one
 * only while the resource method has no {@code @Consumes}, which would let such a request through.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class ContentTypeHttpTest extends AbstractHttpTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "navigate",
        "scroll",
        "dom/remove",
        "execute",
        "mouse/move",
        "screenshot",
        "element/screenshot",
        "element/find",
        "element/action",
        "element/touch",
        "alert/respond"
      })
  void sessionBodyWithoutContentTypeIs415(String operation) {
    assertRejected("/v1/sessions/" + UUID.randomUUID() + "/" + operation);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/v1/sessions", "/v1/capture"})
  void collectionBodyWithoutContentTypeIs415(String path) {
    assertRejected(path);
  }

  private void assertRejected(String path) {
    authed()
        .noContentType()
        .post(path)
        .then()
        .statusCode(415)
        .body("error.code", equalTo("unsupported_media_type"));
  }
}
