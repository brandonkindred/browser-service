package io.browserservice.api.openapi;

import static io.browserservice.api.openapi.OpenApiDocuments.HTTP_METHODS;
import static io.browserservice.api.openapi.OpenApiDocuments.asMap;

import io.browserservice.api.ws.CommandDescriptor;
import io.browserservice.api.ws.CommandDescriptor.NoParams;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Compares the WebSocket command descriptors with the REST operations of an OpenAPI document.
 *
 * <p>Every operation on either side must either be paired with one on the other side or be listed
 * as one-sided with a reason. Paired operations must take the same request:
 *
 * <ul>
 *   <li>both act on an existing session ({@code /v1/sessions/{id}} and a bound command), or
 *       neither;
 *   <li>a REST request body is the schema named after the command's request type;
 *   <li>without a body, the other REST parameters match the request type's fields by name and type.
 * </ul>
 */
final class ApiParity {

  private static final String SESSION_PATH = "/v1/sessions/{id}";
  private static final String SESSION_PARAMETER = "id";
  private static final String SCHEMA_REF = "#/components/schemas/";
  private static final String PARAMETER_REF = "#/components/parameters/";

  /** The schema type of each Java type a REST parameter can carry. */
  private static final Map<Class<?>, String> PARAMETER_TYPES =
      Map.of(
          String.class, "string",
          UUID.class, "string/uuid",
          Integer.class, "integer/int32",
          int.class, "integer/int32",
          Long.class, "integer/int64",
          long.class, "integer/int64",
          Boolean.class, "boolean",
          boolean.class, "boolean");

  /**
   * The operations that are expected to differ.
   *
   * @param pairs WebSocket operation name to the REST {@code operationId} that does the same
   * @param webSocketOnly WebSocket operation name to the reason REST has no counterpart
   * @param restOnly REST {@code operationId} to the reason WebSocket has no counterpart
   */
  record Listing(
      Map<String, String> pairs, Map<String, String> webSocketOnly, Map<String, String> restOnly) {}

  private record RestOperation(
      String where, String path, Map<String, Object> body, List<Map<String, Object>> parameters) {}

  private final Map<String, Object> spec;
  private final Map<String, CommandDescriptor<?>> commands;
  private final Listing listing;
  private final List<String> problems = new ArrayList<>();

  private ApiParity(
      Map<String, CommandDescriptor<?>> commands, Map<String, Object> spec, Listing listing) {
    this.commands = commands;
    this.spec = spec;
    this.listing = listing;
  }

  /** One message per problem, each naming the operation and how to fix it. Empty when in step. */
  static List<String> problems(
      Map<String, CommandDescriptor<?>> commands, Map<String, Object> spec, Listing listing) {
    ApiParity parity = new ApiParity(commands, spec, listing);
    parity.check();
    return parity.problems;
  }

  private void check() {
    Map<String, RestOperation> rest = restOperations();
    if (commands.isEmpty()) {
      problems.add("No WebSocket operations to compare. Pass CommandCatalog.descriptors().");
    }
    if (rest.isEmpty()) {
      problems.add("No REST operations to compare. Check that the OpenAPI document has paths.");
    }
    if (listing.pairs().isEmpty()) {
      problems.add("No operations are paired, so no request types are compared. Fill in PAIRS.");
    }
    checkListing(rest);
    checkUnlisted(rest);
    listing
        .pairs()
        .forEach(
            (name, operationId) -> {
              if (commands.containsKey(name) && rest.containsKey(operationId)) {
                compareRequests(commands.get(name), operationId, rest.get(operationId));
              }
            });
  }

  /** Every entry must still describe an operation that exists, and no operation twice. */
  private void checkListing(Map<String, RestOperation> rest) {
    Map<String, String> pairedRest = new LinkedHashMap<>();
    listing
        .pairs()
        .forEach(
            (name, operationId) -> {
              if (!commands.containsKey(name)) {
                problems.add(
                    "Stale pair: there is no WebSocket operation '"
                        + name
                        + "'. Remove or rename its PAIRS entry.");
              }
              if (!rest.containsKey(operationId)) {
                problems.add(
                    "Stale pair for '"
                        + name
                        + "': there is no REST operation '"
                        + operationId
                        + "'. Correct its PAIRS entry, or move '"
                        + name
                        + "' to WEBSOCKET_ONLY with a reason.");
              }
              String earlier = pairedRest.put(operationId, name);
              if (earlier != null) {
                problems.add(
                    "REST operation '"
                        + operationId
                        + "' is paired with both '"
                        + earlier
                        + "' and '"
                        + name
                        + "'. Keep one PAIRS entry and give the other its own counterpart.");
              }
            });
    listing
        .webSocketOnly()
        .forEach(
            (name, reason) ->
                checkOneSided(
                    "WEBSOCKET_ONLY",
                    name,
                    reason,
                    commands.containsKey(name),
                    listing.pairs().containsKey(name)));
    listing
        .restOnly()
        .forEach(
            (operationId, reason) ->
                checkOneSided(
                    "REST_ONLY",
                    operationId,
                    reason,
                    rest.containsKey(operationId),
                    pairedRest.containsKey(operationId)));
  }

  private void checkOneSided(
      String list, String operation, String reason, boolean exists, boolean paired) {
    if (!exists) {
      problems.add(
          "Stale entry: '" + operation + "' no longer exists. Remove it from " + list + ".");
    }
    if (paired) {
      problems.add(
          "Stale entry: '" + operation + "' is paired in PAIRS. Remove it from " + list + ".");
    }
    if (reason.isBlank()) {
      problems.add("'" + operation + "' has no reason. State one in " + list + ".");
    }
  }

  private void checkUnlisted(Map<String, RestOperation> rest) {
    commands
        .keySet()
        .forEach(
            name -> {
              if (!listing.pairs().containsKey(name)
                  && !listing.webSocketOnly().containsKey(name)) {
                problems.add(
                    "WebSocket operation '"
                        + name
                        + "' has no REST counterpart listed. Add the REST endpoint and pair the two"
                        + " in PAIRS, or add '"
                        + name
                        + "' to WEBSOCKET_ONLY with the reason.");
              }
            });
    rest.forEach(
        (operationId, operation) -> {
          if (!listing.pairs().containsValue(operationId)
              && !listing.restOnly().containsKey(operationId)) {
            problems.add(
                "REST operation '"
                    + operationId
                    + "' ("
                    + operation.where()
                    + ") has no WebSocket counterpart listed. Add a descriptor to CommandCatalog"
                    + " and pair the two in PAIRS, or add '"
                    + operationId
                    + "' to REST_ONLY with the reason.");
          }
        });
  }

  private void compareRequests(
      CommandDescriptor<?> command, String operationId, RestOperation rest) {
    String subject =
        "'" + command.name() + "' and REST '" + operationId + "' (" + rest.where() + ")";
    boolean onSession =
        rest.path().equals(SESSION_PATH) || rest.path().startsWith(SESSION_PATH + "/");
    if (onSession != command.needsSession()) {
      problems.add(
          subject
              + " disagree about the session: the command "
              + (command.needsSession() ? "needs" : "does not need")
              + " a bound session and the REST path "
              + (onSession ? "names" : "does not name")
              + " one. Change the descriptor's binding or the REST path so they agree.");
    }

    Map<String, String> parameters = new TreeMap<>();
    for (Map<String, Object> parameter : rest.parameters()) {
      String name = String.valueOf(parameter.get("name"));
      boolean sessionId =
          onSession && "path".equals(parameter.get("in")) && SESSION_PARAMETER.equals(name);
      if (!sessionId) {
        parameters.put(name, schemaType(asMap(parameter.get("schema"))));
      }
    }
    Class<?> type = command.requestType();
    String typeName = type == NoParams.class ? "no params" : type.getSimpleName();

    if (rest.body() != null) {
      String schema = bodySchema(rest.body());
      if (!type.getSimpleName().equals(schema) || type == NoParams.class) {
        problems.add(
            subject
                + " take different requests: the command takes "
                + typeName
                + " and the REST body is "
                + schema
                + ". Use the same request type in the descriptor and the controller.");
      }
      if (!parameters.isEmpty()) {
        problems.add(
            subject
                + " take different requests: REST also reads the parameter(s) "
                + parameters.keySet()
                + ". Move them into the request type both APIs share.");
      }
      return;
    }

    Map<String, String> fields = new TreeMap<>();
    if (type.isRecord()) {
      for (RecordComponent field : type.getRecordComponents()) {
        fields.put(
            field.getName(),
            PARAMETER_TYPES.getOrDefault(field.getType(), field.getType().getSimpleName()));
      }
    }
    if (!type.isRecord() || !fields.equals(parameters)) {
      problems.add(
          subject
              + " take different requests: the command takes "
              + typeName
              + " "
              + fields
              + " and REST has no body and the parameter(s) "
              + parameters
              + ". Make the request type's fields and the REST parameters match.");
    }
  }

  /** The name of the body's JSON schema, or a description of why it has none. */
  private static String bodySchema(Map<String, Object> body) {
    Map<String, Object> content = asMap(body.get("content"));
    Object ref = asMap(asMap(content.get("application/json")).get("schema")).get("$ref");
    return ref == null
        ? "not a named JSON schema " + content.keySet()
        : String.valueOf(ref).replace(SCHEMA_REF, "");
  }

  private String schemaType(Map<String, Object> schema) {
    Object ref = schema.get("$ref");
    Map<String, Object> resolved =
        ref == null ? schema : component("schemas", String.valueOf(ref).replace(SCHEMA_REF, ""));
    Object format = resolved.get("format");
    return resolved.get("type") + (format == null ? "" : "/" + format);
  }

  private Map<String, Object> component(String kind, String name) {
    return asMap(asMap(asMap(spec.get("components")).get(kind)).get(name));
  }

  /** REST operations by {@code operationId}. */
  private Map<String, RestOperation> restOperations() {
    Map<String, RestOperation> operations = new LinkedHashMap<>();
    asMap(spec.get("paths"))
        .forEach(
            (path, item) ->
                asMap(item)
                    .forEach(
                        (method, value) -> {
                          if (!HTTP_METHODS.contains(method)) {
                            return;
                          }
                          Map<String, Object> operation = asMap(value);
                          String where = method.toUpperCase(Locale.ROOT) + " " + path;
                          Object id = operation.get("operationId");
                          if (id == null) {
                            problems.add(
                                "REST operation "
                                    + where
                                    + " has no operationId. Set one in its @Operation.");
                            return;
                          }
                          List<Map<String, Object>> parameters = new ArrayList<>();
                          addParameters(asMap(item).get("parameters"), parameters);
                          addParameters(operation.get("parameters"), parameters);
                          RestOperation previous =
                              operations.put(
                                  String.valueOf(id),
                                  new RestOperation(
                                      where,
                                      path,
                                      operation.containsKey("requestBody")
                                          ? asMap(operation.get("requestBody"))
                                          : null,
                                      parameters));
                          if (previous != null) {
                            problems.add(
                                "REST operationId '"
                                    + id
                                    + "' is used by both "
                                    + previous.where()
                                    + " and "
                                    + where
                                    + ". Give each its own in @Operation.");
                          }
                        }));
    return operations;
  }

  private void addParameters(Object declared, List<Map<String, Object>> into) {
    if (declared instanceof List<?> list) {
      for (Object entry : list) {
        Map<String, Object> parameter = asMap(entry);
        Object ref = parameter.get("$ref");
        into.add(
            ref == null
                ? parameter
                : component("parameters", String.valueOf(ref).replace(PARAMETER_REF, "")));
      }
    }
  }
}
