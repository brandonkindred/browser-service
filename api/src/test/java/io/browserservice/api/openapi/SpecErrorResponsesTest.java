package io.browserservice.api.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.error.ErrorCode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Checks the committed spec, which {@code SpecExportTest} keeps in step with the code. */
class SpecErrorResponsesTest {

  private static final Set<String> METHODS = Set.of("get", "post", "put", "patch", "delete");
  private static final Pattern NAMED = Pattern.compile("`([a-z_]+)`");

  private record Operation(String path, String id, Map<?, ?> responses) {

    /** The error codes the response for this status names. */
    List<String> codes(String status) {
      Map<?, ?> response = (Map<?, ?>) responses.get(status);
      if (response == null) {
        return List.of();
      }
      String text = String.valueOf(response.get("description"));
      int from = text.indexOf("Error codes: ");
      List<String> codes = new ArrayList<>();
      Matcher match = NAMED.matcher(from < 0 ? "" : text.substring(from));
      while (match.find()) {
        codes.add(match.group(1));
      }
      return codes;
    }
  }

  private static List<Operation> operations() throws IOException {
    Path spec = Path.of("..", "openapi", "generated.yaml");
    Map<?, ?> document = OpenApiDocuments.parse(Files.readString(spec, StandardCharsets.UTF_8));
    List<Operation> operations = new ArrayList<>();
    ((Map<?, ?>) document.get("paths"))
        .forEach(
            (path, item) ->
                ((Map<?, ?>) item)
                    .forEach(
                        (method, op) -> {
                          if (METHODS.contains(method) && path.toString().startsWith("/v1/")) {
                            Map<?, ?> body = (Map<?, ?>) op;
                            operations.add(
                                new Operation(
                                    path.toString(),
                                    body.get("operationId").toString(),
                                    (Map<?, ?>) body.get("responses")));
                          }
                        }));
    return operations;
  }

  @Test
  void everyOperationDocumentsAuthenticationAndRateLimiting() throws IOException {
    assertThat(operations()).isNotEmpty();
    for (Operation op : operations()) {
      assertThat(op.codes("401")).as(op.id()).contains("unauthenticated");
      assertThat(op.codes("429")).as(op.id()).contains("rate_limited");
    }
  }

  @Test
  void sessionOperationsDocumentOwnershipBusyAndOverload() throws IOException {
    for (Operation op : operations()) {
      if (!op.path().startsWith("/v1/sessions/{id}")) {
        continue;
      }
      assertThat(op.codes("403")).as(op.id()).containsExactly("session_forbidden");
      assertThat(op.codes("404")).as(op.id()).contains("session_not_found");
      assertThat(op.codes("409")).as(op.id()).contains("session_held_elsewhere");
      if (!"deleteSession".equals(op.id())) {
        assertThat(op.codes("409")).as(op.id()).contains("session_busy");
        assertThat(op.codes("503"))
            .as(op.id())
            .contains("selenium_circuit_open", "concurrency_exceeded");
      }
    }
  }

  @Test
  void onlyTimedReadsDocumentGatewayTimeout() throws IOException {
    assertThat(operations().stream().filter(op -> !op.codes("504").isEmpty()).map(Operation::id))
        .containsExactlyInAnyOrder("findElement", "getSource", "getPageStatus", "getViewport");
  }

  @Test
  void sessionTypeAndElementHandleErrorsAreOnTheirOperations() throws IOException {
    assertThat(idsNaming("409", "desktop_session_required"))
        .containsExactlyInAnyOrder("moveMouse", "performElementAction", "removeDomElement");
    assertThat(idsNaming("409", "mobile_session_required")).containsExactly("performElementTouch");
    assertThat(idsNaming("404", "element_handle_not_found"))
        .containsExactlyInAnyOrder(
            "captureElementScreenshot", "performElementAction", "performElementTouch", "scroll");
  }

  private static List<String> idsNaming(String status, String code) throws IOException {
    return operations().stream()
        .filter(op -> op.codes(status).contains(code))
        .map(Operation::id)
        .toList();
  }

  @Test
  void errorsParticularToAnOperationAreDocumented() throws IOException {
    assertThat(idsNaming("400", "ssrf_blocked")).containsExactlyInAnyOrder("capture", "navigate");
    assertThat(idsNaming("410", "capture_expired")).containsExactly("getCaptureScreenshot");
    assertThat(idsNaming("410", "capture_evicted")).containsExactly("getCaptureScreenshot");
    assertThat(idsNaming("404", "capture_not_found")).containsExactly("getCaptureScreenshot");
    assertThat(idsNaming("500", "screenshot_encoding_failed"))
        .containsExactlyInAnyOrder("capture", "captureElementScreenshot", "captureScreenshot");
    assertThat(idsNaming("502", "upstream_unavailable")).contains("createSession", "capture");
  }

  @Test
  void everyErrorResponseHasTheErrorBodyAndNamesItsCodes() throws IOException {
    for (Operation op : operations()) {
      assertThat(op.codes("500")).as(op.id()).contains("internal_error");
      op.responses()
          .forEach(
              (status, response) -> {
                if (Integer.parseInt(status.toString()) < 400) {
                  return;
                }
                assertThat(op.codes(status.toString())).as(op.id() + " " + status).isNotEmpty();
                assertThat(String.valueOf(response))
                    .as(op.id() + " " + status)
                    .contains("#/components/schemas/ErrorResponse");
              });
    }
  }

  @Test
  void namedCodesExistAndMatchTheirStatus() throws IOException {
    Map<String, ErrorCode> byCode =
        Arrays.stream(ErrorCode.values())
            .collect(java.util.stream.Collectors.toMap(ErrorCode::getCode, code -> code));
    for (Operation op : operations()) {
      for (Object status : op.responses().keySet()) {
        for (String name : op.codes(status.toString())) {
          assertThat(byCode).as(op.id()).containsKey(name);
          assertThat(byCode.get(name).getHttpStatus().getStatusCode())
              .as(op.id() + " " + name)
              .isEqualTo(Integer.parseInt(status.toString()));
        }
      }
    }
  }
}
