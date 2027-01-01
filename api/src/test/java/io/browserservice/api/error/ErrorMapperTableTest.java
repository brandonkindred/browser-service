package io.browserservice.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonParseException;
import com.looksee.browser.MissingInputException;
import com.looksee.browser.enums.Action;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import jakarta.ws.rs.NotAcceptableException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.WebApplicationException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.NoSuchSessionException;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.UnhandledAlertException;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.remote.UnreachableBrowserException;

class ErrorMapperTableTest {

  private static final Map<Throwable, ErrorCode> CASES =
      Map.ofEntries(
          Map.entry(new AuthenticationFailedException(), ErrorCode.UNAUTHENTICATED),
          Map.entry(new UnauthorizedException(), ErrorCode.UNAUTHENTICATED),
          Map.entry(new ForbiddenException(), ErrorCode.FORBIDDEN),
          Map.entry(new JsonParseException(null, "bad"), ErrorCode.VALIDATION_FAILED),
          Map.entry(new MissingInputException(Action.SEND_KEYS), ErrorCode.VALIDATION_FAILED),
          Map.entry(new NotFoundException(), ErrorCode.ROUTE_NOT_FOUND),
          Map.entry(new NotAllowedException("GET"), ErrorCode.METHOD_NOT_ALLOWED),
          Map.entry(new NotAcceptableException(), ErrorCode.NOT_ACCEPTABLE),
          Map.entry(new NotSupportedException(), ErrorCode.UNSUPPORTED_MEDIA_TYPE),
          Map.entry(new NoSuchElementException("gone"), ErrorCode.ELEMENT_NOT_FOUND),
          Map.entry(new TimeoutException("slow"), ErrorCode.UPSTREAM_TIMEOUT),
          Map.entry(new UnhandledAlertException("alert"), ErrorCode.UNHANDLED_ALERT),
          Map.entry(new StaleElementReferenceException("stale"), ErrorCode.STALE_ELEMENT),
          Map.entry(new CircuitBreakerOpenException("open"), ErrorCode.SELENIUM_CIRCUIT_OPEN),
          Map.entry(new BulkheadException("full"), ErrorCode.CONCURRENCY_EXCEEDED),
          Map.entry(
              new org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException("slow"),
              ErrorCode.SELENIUM_CALL_TIMEOUT),
          Map.entry(new UnreachableBrowserException("down"), ErrorCode.UPSTREAM_UNAVAILABLE),
          Map.entry(new WebDriverException("boom"), ErrorCode.WEBDRIVER_ERROR));

  @Test
  void everyMappedTypeAnswersWithItsCode() {
    assertThat(CASES.keySet().stream().map(Object::getClass).map(Class::getName))
        .containsAll(
            ErrorMapper.mappedTypes().keySet().stream()
                .filter(type -> !type.getName().endsWith("JacksonException"))
                .map(Class::getName)
                .collect(Collectors.toList()));
    CASES.forEach(
        (error, code) ->
            assertThat(ErrorMapper.map(error, "r").code())
                .as(error.getClass().getName())
                .isEqualTo(code));
  }

  @Test
  void unlistedSubclassTakesParentCode() {
    assertThat(ErrorMapper.map(new NoSuchSessionException("x"), "r").code())
        .isEqualTo(ErrorCode.WEBDRIVER_ERROR);
  }

  @Test
  void listedSubclassKeepsOwnCode() {
    for (Throwable error :
        List.of(
            new StaleElementReferenceException("stale"), new UnreachableBrowserException("down"))) {
      assertThat(error).isInstanceOf(WebDriverException.class);
      assertThat(ErrorMapper.map(error, "r").code()).isNotEqualTo(ErrorCode.WEBDRIVER_ERROR);
    }
  }

  @Test
  void wrappedUnreadableBodyFailsValidation() {
    Throwable wrapped = new WebApplicationException(new JsonParseException(null, "secret"));

    ErrorMapper.Mapped mapped = ErrorMapper.map(wrapped, "r");

    assertThat(mapped.code()).isEqualTo(ErrorCode.VALIDATION_FAILED);
    assertThat(mapped.body().message()).isEqualTo("malformed request body");
  }

  @Test
  void unexpectedErrorHidesItsMessage() {
    ErrorMapper.Mapped mapped = ErrorMapper.map(new IllegalStateException("secret"), "r");

    assertThat(mapped.code()).isEqualTo(ErrorCode.INTERNAL_ERROR);
    assertThat(mapped.body().message()).isEqualTo("an unexpected error occurred");
  }

  @Test
  void onlyRateLimitAndOpenCircuitHaveRetryHints() {
    assertThat(Arrays.stream(ErrorCode.values()).filter(ErrorCode::hasRetryHint))
        .containsExactlyInAnyOrder(ErrorCode.RATE_LIMITED, ErrorCode.SELENIUM_CIRCUIT_OPEN);
  }
}
