package io.browserservice.api.error;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.browserservice.api.testsupport.TestTokens;
import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.response.Response;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class RequestIdFilterTest {

  private final RequestIdFilter filter = new RequestIdFilter();

  @AfterEach
  void clearMdc() {
    MDC.remove(RequestIdFilter.MDC_KEY);
  }

  @Test
  void generatesIdWhenMissingAndSetsHeader() {
    ContainerRequestContext request = mock(ContainerRequestContext.class);

    filter.filter(request);
    String id = RequestIdFilter.currentRequestId();

    assertThat(id).isNotBlank();
    verify(request).setProperty(RequestIdFilter.MDC_KEY, id);
    assertThat(respond(request, id).getFirst(RequestIdFilter.HEADER)).isEqualTo(id);
    assertThat(RequestIdFilter.currentRequestId()).isNull();
  }

  @Test
  void reusesProvidedHeader() {
    ContainerRequestContext request = mock(ContainerRequestContext.class);
    when(request.getHeaderString(RequestIdFilter.HEADER)).thenReturn("abc-123");

    filter.filter(request);

    assertThat(RequestIdFilter.currentRequestId()).isEqualTo("abc-123");
    verify(request).setProperty(eq(RequestIdFilter.MDC_KEY), eq("abc-123"));
  }

  @Test
  void blankHeaderIsTreatedAsMissing() {
    ContainerRequestContext request = mock(ContainerRequestContext.class);
    when(request.getHeaderString(RequestIdFilter.HEADER)).thenReturn("  ");

    filter.filter(request);

    assertThat(RequestIdFilter.currentRequestId()).isNotBlank();
    verify(request).setProperty(eq(RequestIdFilter.MDC_KEY), anyString());
  }

  @Test
  void currentRequestIdReadsMdc() {
    MDC.put(RequestIdFilter.MDC_KEY, "xyz");

    assertThat(RequestIdFilter.currentRequestId()).isEqualTo("xyz");
  }

  @Test
  void providedIdIsReturnedInHeaderAndErrorBody() {
    getUnknownSession("abc-123")
        .then()
        .statusCode(404)
        .header(RequestIdFilter.HEADER, "abc-123")
        .body("error.code", equalTo("session_not_found"))
        .body("error.request_id", equalTo("abc-123"));
  }

  @Test
  void generatedIdIsReturnedInHeaderAndErrorBody() {
    Response response = getUnknownSession(null);

    response.then().statusCode(404);
    String id = response.getHeader(RequestIdFilter.HEADER);
    assertThat(id).isNotBlank();
    assertThat(response.jsonPath().getString("error.request_id")).isEqualTo(id);
  }

  private MultivaluedMap<String, Object> respond(ContainerRequestContext request, String id) {
    ContainerResponseContext response = mock(ContainerResponseContext.class);
    MultivaluedMap<String, Object> headers = new MultivaluedHashMap<>();
    when(request.getProperty(RequestIdFilter.MDC_KEY)).thenReturn(id);
    when(response.getHeaders()).thenReturn(headers);
    filter.filter(request, response);
    return headers;
  }

  private static Response getUnknownSession(String requestId) {
    var spec = given().header("Authorization", "Bearer " + TestTokens.mint("alice"));
    if (requestId != null) {
      spec.header(RequestIdFilter.HEADER, requestId);
    }
    return spec.when().get("/v1/sessions/" + UUID.randomUUID());
  }
}
