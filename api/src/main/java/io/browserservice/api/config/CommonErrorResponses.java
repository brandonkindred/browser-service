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
 * Adds to a {@code /v1/} operation the errors that it shares with others: authentication, rate
 * limiting and, for an operation on a session, ownership, a busy session and overload. Each
 * response names its codes. A response written on the controller keeps its description.
 */
final class CommonErrorResponses {

  private static final String SESSION_PATH = "/v1/sessions/{id}";

  private static final Set<String> SESSION_LAUNCHERS = Set.of("createSession", "capture");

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

  private static final Set<String> MOBILE_ONLY = Set.of("performElementTouch");

  private CommonErrorResponses() {}

  static void add(String path, Operation op) {
    Map<Integer, Set<ErrorCode>> byStatus = new TreeMap<>();
    for (ErrorCode code : codesFor(path, op.getOperationId())) {
      byStatus
          .computeIfAbsent(
              code.getHttpStatus().getStatusCode(), s -> EnumSet.noneOf(ErrorCode.class))
          .add(code);
    }
    byStatus.forEach((status, codes) -> describe(op, String.valueOf(status), codes));
  }

  private static Set<ErrorCode> codesFor(String path, String operationId) {
    Set<ErrorCode> codes =
        EnumSet.of(
            ErrorCode.UNAUTHENTICATED,
            ErrorCode.INVALID_CLAIMS,
            ErrorCode.MISSING_SUBJECT_CLAIM,
            ErrorCode.MISSING_TENANT_CLAIM,
            ErrorCode.RATE_LIMITED);
    if (SESSION_LAUNCHERS.contains(operationId)) {
      codes.add(ErrorCode.SESSION_CAP_EXCEEDED);
      codes.add(ErrorCode.GRID_EXHAUSTED);
    }
    // A capture runs under the same kind of circuit breaker and bulkhead as a session command.
    if ("capture".equals(operationId)) {
      addOverload(codes);
    }
    if (path.startsWith(SESSION_PATH)) {
      addSessionErrors(codes, operationId);
    }
    return codes;
  }

  private static void addSessionErrors(Set<ErrorCode> codes, String operationId) {
    codes.add(ErrorCode.SESSION_FORBIDDEN);
    codes.add(ErrorCode.SESSION_NOT_FOUND);
    codes.add(ErrorCode.SESSION_HELD_ELSEWHERE);
    // A close takes neither the session lock nor the guard.
    if ("deleteSession".equals(operationId)) {
      return;
    }
    codes.add(ErrorCode.SESSION_BUSY);
    addOverload(codes);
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
