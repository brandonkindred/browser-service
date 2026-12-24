package io.browserservice.api.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.ws.CommandDescriptor;
import io.browserservice.api.ws.CommandDescriptor.Binding;
import io.browserservice.api.ws.CommandDescriptor.NoParams;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Proves that {@link ApiParity} reports each kind of drift, using deliberately drifted inputs. */
class ApiParityRulesTest {

  private record NavigateRequest(String url) {}

  private record OtherRequest(String url) {}

  private record FetchRequest(UUID captureId) {}

  private record TextFetchRequest(String captureId) {}

  private record RenamedFetchRequest(UUID id) {}

  private static final String SPEC =
      """
      paths:
        /v1/sessions/{id}/navigate:
          post:
            operationId: navigate
            parameters:
            - {name: id, in: path, schema: {$ref: '#/components/schemas/UUID'}}
            requestBody:
              content:
                application/json:
                  schema: {$ref: '#/components/schemas/NavigateRequest'}
        /v1/capture/{captureId}:
          get:
            operationId: fetch
            parameters:
            - {name: captureId, in: path, schema: {$ref: '#/components/schemas/UUID'}}
        /healthz:
          get:
            operationId: healthz
      components:
        schemas:
          UUID: {type: string, format: uuid}
      """;

  private final Map<String, CommandDescriptor<?>> commands = new LinkedHashMap<>();
  private Map<String, Object> spec = OpenApiDocuments.parse(SPEC);
  private final Map<String, String> pairs =
      new LinkedHashMap<>(Map.of("nav.go", "navigate", "capture.get", "fetch"));
  private final Map<String, String> webSocketOnly =
      new LinkedHashMap<>(Map.of("session.attach", "no REST equivalent"));
  private final Map<String, String> restOnly = new LinkedHashMap<>(Map.of("healthz", "probe"));

  ApiParityRulesTest() {
    command("nav.go", NavigateRequest.class, Binding.BOUND);
    command("capture.get", FetchRequest.class, Binding.ANY);
    command("session.attach", NoParams.class, Binding.UNBOUND);
  }

  private <R> void command(String name, Class<R> type, Binding binding) {
    commands.put(name, new CommandDescriptor<>(name, type, binding, false, (conn, req) -> null));
  }

  private List<String> problems() {
    return ApiParity.problems(
        commands, spec, new ApiParity.Listing(pairs, webSocketOnly, restOnly));
  }

  private void edit(String from, String to) {
    assertThat(SPEC).contains(from);
    spec = OpenApiDocuments.parse(SPEC.replace(from, to));
  }

  private void assertOnlyProblem(String... fragments) {
    assertThat(problems()).singleElement().asString().contains(fragments);
  }

  @Test
  void matchingInputsHaveNoProblems() {
    assertThat(problems()).isEmpty();
  }

  @Test
  void unlistedWebSocketOperationFails() {
    command("nav.back", NoParams.class, Binding.BOUND);

    assertOnlyProblem("'nav.back'", "Add the REST endpoint", "WEBSOCKET_ONLY");
  }

  @Test
  void unlistedRestOperationFails() {
    edit("paths:\n", "paths:\n  /v1/sessions:\n    get:\n      operationId: listSessions\n");

    assertOnlyProblem(
        "'listSessions'", "GET /v1/sessions", "Add a descriptor to CommandCatalog", "REST_ONLY");
  }

  @Test
  void bodySchemaThatDiffersFromTheRequestTypeFails() {
    command("nav.go", OtherRequest.class, Binding.BOUND);

    assertOnlyProblem(
        "'nav.go'", "'navigate'", "OtherRequest", "NavigateRequest", "Use the same request type");
  }

  @Test
  void bodyForCommandWithoutParamsFails() {
    command("nav.go", NoParams.class, Binding.BOUND);

    assertOnlyProblem("'nav.go'", "no params", "NavigateRequest");
  }

  @Test
  void inlineBodySchemaFails() {
    edit("schema: {$ref: '#/components/schemas/NavigateRequest'}", "schema: {type: object}");

    assertOnlyProblem("'nav.go'", "not a named JSON schema");
  }

  @Test
  void extraRestParameterBesideBodyFails() {
    edit(
        "      requestBody:",
        "      - {name: wait, in: query, schema: {type: boolean}}\n      requestBody:");

    assertOnlyProblem("'nav.go'", "[wait]", "Move them into the request type");
  }

  @Test
  void parameterOfAnotherTypeFails() {
    command("capture.get", TextFetchRequest.class, Binding.ANY);

    assertOnlyProblem("'capture.get'", "{captureId=string}", "{captureId=string/uuid}");
  }

  @Test
  void parameterOfAnotherNameFails() {
    command("capture.get", RenamedFetchRequest.class, Binding.ANY);

    assertOnlyProblem("'capture.get'", "{id=string/uuid}", "{captureId=string/uuid}");
  }

  @Test
  void restParameterForCommandWithoutParamsFails() {
    command("capture.get", NoParams.class, Binding.ANY);

    assertOnlyProblem("'capture.get'", "no params", "captureId");
  }

  @Test
  void sessionBindingThatDiffersFromThePathFails() {
    command("capture.get", FetchRequest.class, Binding.BOUND);

    assertOnlyProblem("'capture.get'", "disagree about the session");
  }

  @Test
  void removedWebSocketOperationMakesItsPairStale() {
    commands.remove("nav.go");

    assertOnlyProblem("Stale pair", "'nav.go'", "PAIRS");
  }

  @Test
  void removedRestOperationMakesItsPairStale() {
    edit("operationId: fetch", "operationId: fetchRenamed");

    assertThat(problems())
        .hasSize(2)
        .anySatisfy(p -> assertThat(p).contains("Stale pair for 'capture.get'", "'fetch'"))
        .anySatisfy(p -> assertThat(p).contains("'fetchRenamed'", "no WebSocket counterpart"));
  }

  @Test
  void exceptionForMissingOperationFails() {
    webSocketOnly.put("gone.ws", "reason");
    restOnly.put("goneRest", "reason");

    assertThat(problems())
        .containsExactly(
            "Stale entry: 'gone.ws' no longer exists. Remove it from WEBSOCKET_ONLY.",
            "Stale entry: 'goneRest' no longer exists. Remove it from REST_ONLY.");
  }

  @Test
  void exceptionForPairedOperationFails() {
    webSocketOnly.put("nav.go", "reason");
    restOnly.put("navigate", "reason");

    assertThat(problems())
        .containsExactly(
            "Stale entry: 'nav.go' is paired in PAIRS. Remove it from WEBSOCKET_ONLY.",
            "Stale entry: 'navigate' is paired in PAIRS. Remove it from REST_ONLY.");
  }

  @Test
  void exceptionWithoutReasonFails() {
    restOnly.put("healthz", " ");

    assertOnlyProblem("'healthz' has no reason", "REST_ONLY");
  }

  @Test
  void twoCommandsPairedWithOneRestOperationFail() {
    command("nav.again", NavigateRequest.class, Binding.BOUND);
    pairs.put("nav.again", "navigate");

    assertOnlyProblem("'navigate' is paired with both 'nav.go' and 'nav.again'");
  }

  @Test
  void restOperationWithoutAnIdFails() {
    edit("operationId: healthz", "summary: probe");
    restOnly.clear();

    assertOnlyProblem("GET /healthz has no operationId");
  }

  @Test
  void repeatedOperationIdFails() {
    edit("operationId: healthz", "operationId: fetch");
    restOnly.clear();

    assertThat(problems()).anySatisfy(p -> assertThat(p).contains("'fetch' is used by both"));
  }

  @Test
  void emptyInputsDoNotPass() {
    commands.clear();
    pairs.clear();
    webSocketOnly.clear();
    restOnly.clear();
    spec = Map.of();

    assertThat(problems())
        .hasSize(3)
        .anySatisfy(p -> assertThat(p).startsWith("No WebSocket operations"))
        .anySatisfy(p -> assertThat(p).startsWith("No REST operations"))
        .anySatisfy(p -> assertThat(p).startsWith("No operations are paired"));
  }
}
