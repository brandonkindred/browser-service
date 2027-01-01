package io.browserservice.api.error;

import com.fasterxml.jackson.core.JacksonException;
import com.looksee.browser.MissingInputException;
import io.browserservice.api.dto.ErrorDetail;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import jakarta.ws.rs.NotAcceptableException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.UnhandledAlertException;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.remote.UnreachableBrowserException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ErrorMapper {

  private static final Logger log = LoggerFactory.getLogger(ErrorMapper.class);

  // Match the @CircuitBreaker delay on SeleniumGuard (30s). GlobalExceptionHandler reads
  // this off ErrorDetail.details and emits a Retry-After header.
  public static final String RETRY_AFTER_KEY = "retry_after_seconds";

  private static final int CIRCUIT_OPEN_RETRY_AFTER_SECONDS = 30;

  /** How one exception type, and any subclass without a row of its own, is answered. */
  private record Row(
      ErrorCode code, Function<Throwable, String> message, Map<String, Object> details) {}

  private static final Map<Class<? extends Throwable>, Row> TABLE = buildRows();

  private ErrorMapper() {}

  public record Mapped(ErrorCode code, ErrorDetail body) {

    public Response.Status status() {
      return code.getHttpStatus();
    }
  }

  public static Mapped map(Throwable t, String requestId) {
    if (t instanceof ApiException ex) {
      return build(ex.getErrorCode(), ex.getMessage(), ex.getDetails(), requestId);
    }
    // RESTEasy wraps a request body it cannot parse in a WebApplicationException.
    Throwable error =
        t instanceof WebApplicationException && t.getCause() instanceof JacksonException
            ? t.getCause()
            : t;
    Row row = rowFor(error.getClass());
    if (row == null) {
      log.error("unexpected error", t);
      return build(ErrorCode.INTERNAL_ERROR, "an unexpected error occurred", null, requestId);
    }
    if (row.code() == ErrorCode.WEBDRIVER_ERROR) {
      log.warn("webdriver error", t);
    }
    return build(row.code(), row.message().apply(error), row.details(), requestId);
  }

  /** The row of the closest ancestor in the table, so the most specific type wins. */
  private static Row rowFor(Class<?> type) {
    for (Class<?> c = type; c != null; c = c.getSuperclass()) {
      Row row = TABLE.get(c);
      if (row != null) {
        return row;
      }
    }
    return null;
  }

  /** The exception types with a row of their own. */
  static Map<Class<? extends Throwable>, ErrorCode> mappedTypes() {
    Map<Class<? extends Throwable>, ErrorCode> types = new LinkedHashMap<>();
    TABLE.forEach((type, row) -> types.put(type, row.code()));
    return types;
  }

  private static Map<Class<? extends Throwable>, Row> buildRows() {
    Map<Class<? extends Throwable>, Row> rows = new LinkedHashMap<>();
    // quarkus-oidc raises AuthenticationFailedException on invalid tokens (bad
    // signature, wrong issuer/audience, expired) and UnauthorizedException on
    // missing credentials. Render both through the standard ErrorResponse shape
    // so clients get a consistent JSON body, not the framework's bare 401.
    fixed(
        rows,
        AuthenticationFailedException.class,
        ErrorCode.UNAUTHENTICATED,
        "invalid bearer token");
    fixed(rows, UnauthorizedException.class, ErrorCode.UNAUTHENTICATED, "authentication required");
    fixed(rows, ForbiddenException.class, ErrorCode.FORBIDDEN, "access denied");
    fixed(rows, JacksonException.class, ErrorCode.VALIDATION_FAILED, "malformed request body");
    echo(rows, MissingInputException.class, ErrorCode.VALIDATION_FAILED);
    echo(rows, NotFoundException.class, ErrorCode.ROUTE_NOT_FOUND);
    echo(rows, NotAllowedException.class, ErrorCode.METHOD_NOT_ALLOWED);
    echo(rows, NotAcceptableException.class, ErrorCode.NOT_ACCEPTABLE);
    echo(rows, NotSupportedException.class, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    echo(rows, NoSuchElementException.class, ErrorCode.ELEMENT_NOT_FOUND);
    echo(rows, TimeoutException.class, ErrorCode.UPSTREAM_TIMEOUT);
    echo(rows, UnhandledAlertException.class, ErrorCode.UNHANDLED_ALERT);
    echo(rows, StaleElementReferenceException.class, ErrorCode.STALE_ELEMENT);
    rows.put(
        CircuitBreakerOpenException.class,
        new Row(
            ErrorCode.SELENIUM_CIRCUIT_OPEN,
            t -> "upstream selenium is degraded; circuit breaker is open",
            Map.of(RETRY_AFTER_KEY, CIRCUIT_OPEN_RETRY_AFTER_SECONDS)));
    // No Retry-After: bulkhead holders are bounded only by their per-method @Timeout (some have
    // none), so any specific hint would be misleading. Clients should back off themselves.
    fixed(
        rows,
        BulkheadException.class,
        ErrorCode.CONCURRENCY_EXCEEDED,
        "too many concurrent webdriver operations on this replica");
    echo(
        rows,
        org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException.class,
        ErrorCode.SELENIUM_CALL_TIMEOUT);
    echo(rows, UnreachableBrowserException.class, ErrorCode.UPSTREAM_UNAVAILABLE);
    echo(rows, WebDriverException.class, ErrorCode.WEBDRIVER_ERROR);
    return rows;
  }

  /** A row that answers with a message of our own. */
  private static void fixed(
      Map<Class<? extends Throwable>, Row> rows,
      Class<? extends Throwable> type,
      ErrorCode code,
      String message) {
    rows.put(type, new Row(code, t -> message, null));
  }

  /** A row that passes on the exception's first message line. */
  private static void echo(
      Map<Class<? extends Throwable>, Row> rows, Class<? extends Throwable> type, ErrorCode code) {
    rows.put(type, new Row(code, ErrorMapper::safeMessage, null));
  }

  public static String safeMessage(Throwable ex) {
    String msg = ex.getMessage();
    if (msg == null || msg.isBlank()) {
      return ex.getClass().getSimpleName();
    }
    int newline = msg.indexOf('\n');
    return newline > 0 ? msg.substring(0, newline) : msg;
  }

  private static Mapped build(
      ErrorCode code, String message, Map<String, Object> details, String requestId) {
    return new Mapped(code, new ErrorDetail(code.getCode(), message, details, requestId));
  }
}
