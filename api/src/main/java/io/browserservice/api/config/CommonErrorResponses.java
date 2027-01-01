package io.browserservice.api.config;

import io.browserservice.api.error.ErrorCode;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.eclipse.microprofile.openapi.OASFactory;
import org.eclipse.microprofile.openapi.models.Operation;
import org.eclipse.microprofile.openapi.models.responses.APIResponse;
import org.eclipse.microprofile.openapi.models.responses.APIResponses;

/**
 * Adds to a {@code /v1/} operation the errors it can return, with the error body and the names of
 * their codes. A response declared on the controller keeps its description. An unknown route or
 * method belongs to no operation, so those errors are left out.
 */
final class CommonErrorResponses {

  private static final String CAPTURE = "capture";

  private static final String SESSION_PATH = "/v1/sessions/{id}";

  private static final Set<String> SESSION_LAUNCHERS = Set.of("createSession", CAPTURE);

  /** Reads that run under the WebDriver timeout. */
  private static final Set<String> TIMED =
      Set.of("findElement", "getSource", "getPageStatus", "getViewport");

  /** Operations that look up an element handle the client names. */
  private static final Set<String> HANDLE_USERS =
      Set.of("captureElementScreenshot", "performElementAction", "performElementTouch", "scroll");

  private static final Set<String> DESKTOP_ONLY =
      Set.of("moveMouse", "performElementAction", "removeDomElement");

  /** Operations that send the browser no command an open alert would block. */
  private static final Set<String> ALERT_SAFE = Set.of("getSession", "getAlert", "respondToAlert");

  /** Operations that reject a URL the navigation policy blocks. */
  private static final Set<String> NAVIGATORS = Set.of(CAPTURE, "navigate");

  private static final Set<String> SCREENSHOTS =
      Set.of(CAPTURE, "captureElementScreenshot", "captureScreenshot");

  /** Operations that can fail on a page command or script that takes too long. */
  private static final Set<String> SLOW_PAGE = Set.of(CAPTURE, "executeScript");

  /** Operations on a session that surface no driver failure. */
  private static final Set<String> NO_DRIVER_ERRORS = Set.of("deleteSession", "getSession");

  private static final Set<String> MOBILE_ONLY = Set.of("performElementTouch");

  private CommonErrorResponses() {}

  static void add(String path, Operation op) {
    Set<ErrorCode> all = codesFor(path, op.getOperationId());
    if (op.getRequestBody() != null) {
      all.add(ErrorCode.VALIDATION_FAILED);
      all.add(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    }
    // Only an operation that answers with a body has a media type to negotiate.
    if (hasSuccessBody(op)) {
      all.add(ErrorCode.NOT_ACCEPTABLE);
    }
    Map<Integer, Set<ErrorCode>> byStatus = new TreeMap<>();
    for (ErrorCode code : all) {
      byStatus
          .computeIfAbsent(
              code.getHttpStatus().getStatusCode(), s -> EnumSet.noneOf(ErrorCode.class))
          .add(code);
    }
    byStatus.forEach((status, codes) -> describe(op, String.valueOf(status), codes));
  }

  private static boolean hasSuccessBody(Operation op) {
    return op.getResponses().getAPIResponses().entrySet().stream()
        .anyMatch(e -> e.getKey().startsWith("2") && e.getValue().getContent() != null);
  }

  private static Set<ErrorCode> codesFor(String path, String operationId) {
    Set<ErrorCode> codes =
        EnumSet.of(
            ErrorCode.UNAUTHENTICATED,
            ErrorCode.INVALID_CLAIMS,
            ErrorCode.MISSING_SUBJECT_CLAIM,
            ErrorCode.MISSING_TENANT_CLAIM,
            ErrorCode.RATE_LIMITED,
            ErrorCode.INTERNAL_ERROR);
    if (SESSION_LAUNCHERS.contains(operationId)) {
      codes.add(ErrorCode.SESSION_CAP_EXCEEDED);
      codes.add(ErrorCode.GRID_EXHAUSTED);
    }
    // A capture runs under the same kind of circuit breaker and bulkhead as a session command.
    if (CAPTURE.equals(operationId)) {
      addOverload(codes);
    }
    if (path.startsWith(SESSION_PATH)) {
      addSessionErrors(codes, operationId);
    }
    addOperationErrors(codes, operationId);
    return codes;
  }

  private static void addOperationErrors(Set<ErrorCode> codes, String operationId) {
    if (NAVIGATORS.contains(operationId)) {
      codes.add(ErrorCode.SSRF_BLOCKED);
    }
    if (SCREENSHOTS.contains(operationId)) {
      codes.add(ErrorCode.SCREENSHOT_ENCODING_FAILED);
    }
    if (SLOW_PAGE.contains(operationId)) {
      codes.add(ErrorCode.UPSTREAM_TIMEOUT);
    }
    if ("createSession".equals(operationId)) {
      codes.add(ErrorCode.UPSTREAM_UNAVAILABLE);
    }
    // A capture loads a page of the caller's choosing and can look up an element on it.
    if (CAPTURE.equals(operationId)) {
      addDriverErrors(codes);
      codes.add(ErrorCode.UNHANDLED_ALERT);
      codes.add(ErrorCode.STALE_ELEMENT);
    }
    if ("getCaptureScreenshot".equals(operationId)) {
      codes.add(ErrorCode.VALIDATION_FAILED);
      codes.add(ErrorCode.CAPTURE_NOT_FOUND);
      codes.add(ErrorCode.CAPTURE_EXPIRED);
      codes.add(ErrorCode.CAPTURE_EVICTED);
    }
  }

  private static void addDriverErrors(Set<ErrorCode> codes) {
    codes.add(ErrorCode.UPSTREAM_UNAVAILABLE);
    codes.add(ErrorCode.WEBDRIVER_ERROR);
  }

  private static void addSessionErrors(Set<ErrorCode> codes, String operationId) {
    codes.add(ErrorCode.SESSION_FORBIDDEN);
    codes.add(ErrorCode.SESSION_NOT_FOUND);
    codes.add(ErrorCode.SESSION_EXPIRED);
    codes.add(ErrorCode.SESSION_HELD_ELSEWHERE);
    // A close takes neither the session lock nor the guard.
    if ("deleteSession".equals(operationId)) {
      return;
    }
    codes.add(ErrorCode.SESSION_BUSY);
    addOverload(codes);
    if (!NO_DRIVER_ERRORS.contains(operationId)) {
      addDriverErrors(codes);
    }
    if (TIMED.contains(operationId)) {
      codes.add(ErrorCode.SELENIUM_CALL_TIMEOUT);
    }
    if (HANDLE_USERS.contains(operationId)) {
      codes.add(ErrorCode.ELEMENT_HANDLE_NOT_FOUND);
    }
    if (HANDLE_USERS.contains(operationId) || "findElement".equals(operationId)) {
      codes.add(ErrorCode.STALE_ELEMENT);
    }
    if (!ALERT_SAFE.contains(operationId)) {
      codes.add(ErrorCode.UNHANDLED_ALERT);
    }
    if (DESKTOP_ONLY.contains(operationId)) {
      codes.add(ErrorCode.DESKTOP_SESSION_REQUIRED);
    }
    if (MOBILE_ONLY.contains(operationId)) {
      codes.add(ErrorCode.MOBILE_SESSION_REQUIRED);
    }
  }

  private static void addOverload(Set<ErrorCode> codes) {
    codes.add(ErrorCode.SELENIUM_CIRCUIT_OPEN);
    codes.add(ErrorCode.CONCURRENCY_EXCEEDED);
  }

  private static void describe(Operation op, String status, Set<ErrorCode> codes) {
    APIResponses responses = op.getResponses();
    APIResponse response = responses.getAPIResponse(status);
    if (response == null) {
      response = OASFactory.createAPIResponse();
      responses.addAPIResponse(status, response);
    }
    if (response.getContent() == null) {
      response.setContent(errorContent());
    }
    String names =
        codes.stream()
            .map(code -> "`" + code.getCode() + "`")
            .collect(Collectors.joining(", ", "Error codes: ", "."));
    String written = response.getDescription();
    // The filter runs more than once, so the codes may already be there.
    if (written == null || written.isBlank()) {
      response.setDescription(names);
    } else if (!written.contains("Error codes: ")) {
      response.setDescription(written + ". " + names);
    }
  }

  private static org.eclipse.microprofile.openapi.models.media.Content errorContent() {
    return OASFactory.createContent()
        .addMediaType(
            "application/json",
            OASFactory.createMediaType()
                .schema(OASFactory.createSchema().ref("#/components/schemas/ErrorResponse")));
  }
}
