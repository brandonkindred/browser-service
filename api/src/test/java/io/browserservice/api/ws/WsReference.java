package io.browserservice.api.ws;

import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import io.browserservice.api.service.AlertService;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.ws.CommandDescriptor.Binding;
import io.browserservice.api.ws.dto.BinaryHeaderFrame;
import io.browserservice.api.ws.dto.CommandFrame;
import io.browserservice.api.ws.dto.ResponseFrame;
import io.browserservice.api.ws.push.WatcherCoordinator;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.mockito.invocation.InvocationOnMock;

/**
 * Renders {@code docs/websocket-api.md} from the {@link CommandCatalog}. Field names and response
 * enum values come from the application's JSON mapper, and each response from running the
 * operation's handler over mocked services.
 */
final class WsReference {

  /** Operations that the services refuse on one kind of session. */
  static final Map<String, String> SESSION_KIND =
      Map.of(
          "element.action", "Desktop sessions only (`desktop_session_required`).",
          "mouse.move", "Desktop sessions only (`desktop_session_required`).",
          "dom.remove", "Desktop sessions only (`desktop_session_required`).",
          "touch.tap", "Mobile sessions only (`mobile_session_required`).");

  /** Field descriptions, by {@code op.field}, where the WebSocket differs from the DTO's schema. */
  private static final Map<String, String> DESCRIPTIONS =
      Map.of(
          "element.action.input",
          "Text to type. Required for `sendKeys`",
          "touch.tap.input",
          "Text to type. Required for `sendKeys`",
          "screenshot.page.encoding",
          ignoredEncoding(),
          "screenshot.element.encoding",
          ignoredEncoding(),
          "session.attach.session_id",
          "Session to bind the connection to",
          "capture.fetchScreenshot.capture_id",
          "`capture_id` returned by `capture.run`");

  /** One property of a request or response, as named on the wire. */
  record Property(Field field, String name) {
    boolean required() {
      return field.isAnnotationPresent(NotNull.class)
          || field.isAnnotationPresent(NotBlank.class)
          // RequestValidator.parse requires every UUID.
          || field.getType() == UUID.class;
    }
  }

  private final ObjectMapper mapper;
  private final Map<String, CommandDescriptor<?>> descriptors;
  private final Deque<Class<?>> pendingTypes = new ArrayDeque<>();
  private final Set<Class<?>> types = new LinkedHashSet<>();

  WsReference(ObjectMapper mapper) {
    this.mapper = mapper;
    this.descriptors = mockedCatalog().descriptors();
  }

  static CommandCatalog mockedCatalog() {
    return new CommandCatalog(
        mock(SessionService.class, WsReference::mockedResult),
        mock(BrowserOperationsService.class, WsReference::mockedResult),
        mock(ElementOperationsService.class, WsReference::mockedResult),
        mock(AlertService.class, WsReference::mockedResult),
        mock(CaptureService.class, WsReference::mockedResult),
        new SessionBindings(
            new WsSessionConnections(), mock(WatcherCoordinator.class), mock(SessionStore.class)));
  }

  private static Object mockedResult(InvocationOnMock call) {
    Class<?> type = call.getMethod().getReturnType();
    return type == void.class ? null : mock(type);
  }

  /** What the operation's handler returns: a mock of the response type, a binary, or null. */
  <R> Object result(CommandDescriptor<R> descriptor) {
    WsConnectionState conn =
        new WsConnectionState(
            CallerId.of("tenant", "subject"),
            "c",
            "w",
            new SerialExecutor(Runnable::run),
            new Semaphore(1));
    if (descriptor.binding() == Binding.BOUND) {
      conn.bind(UUID.randomUUID());
    }
    return descriptor.handler().handle(conn, mock(descriptor.requestType()));
  }

  List<Property> properties(Class<?> type) {
    return mapper
        .getSerializationConfig()
        .introspect(mapper.constructType(type))
        .findProperties()
        .stream()
        .map(p -> new Property(field(type, p), p.getName()))
        .toList();
  }

  private static Field field(Class<?> type, BeanPropertyDefinition property) {
    try {
      return type.getDeclaredField(property.getInternalName());
    } catch (NoSuchFieldException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The values a request accepts for an enum, ignoring case. */
  static List<String> requestValues(Class<?> type) {
    return Arrays.stream(type.getEnumConstants())
        .map(WsReference::requestValue)
        // The engine's placeholder for an action it does not know.
        .filter(v -> !v.equals("unknown"))
        .toList();
  }

  private static String requestValue(Object constant) {
    try {
      // The engine's enums are read by their short name, not their constant name.
      return (String) constant.getClass().getMethod("getShortName").invoke(constant);
    } catch (NoSuchMethodException e) {
      return ((Enum<?>) constant).name();
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  String render(String regenerateCommand) {
    pendingTypes.clear();
    types.clear();
    StringBuilder out = new StringBuilder();
    header(out, regenerateCommand);
    out.append("## Operations\n\n");
    out.append("| Operation | Needs a session | Response |\n|---|---|---|\n");
    for (CommandDescriptor<?> d : descriptors.values()) {
      out.append("| [`")
          .append(d.name())
          .append("`](#")
          .append(anchor(d.name()))
          .append(") | ")
          .append(d.needsSession() ? "yes" : "no")
          .append(" | ")
          .append(response(d))
          .append(" |\n");
    }
    for (CommandDescriptor<?> d : descriptors.values()) {
      operation(out, d);
    }
    out.append("\n## Response types\n");
    while (!pendingTypes.isEmpty()) {
      responseType(out, pendingTypes.remove());
    }
    return out.toString();
  }

  private void header(StringBuilder out, String regenerateCommand) {
    out.append(
        """
        <!-- Generated from CommandCatalog by WsReferenceTest. Do not edit by hand. -->

        # WebSocket API reference

        Regenerate this page from the repository root after changing an operation:

        ```bash
        %s
        ```

        ## Connecting

        Connect to `/v1/ws/sessions` with the subprotocols `bearer, <jwt>`. Send each command as a
        text frame. `id` is yours to choose and is echoed in the answer. `params` holds the request
        fields listed below.

        ```json
        %s
        ```

        A successful command is answered by a text frame. `result` is left out when the operation
        returns nothing.

        ```json
        %s
        ```

        A failed command has `ok` set to `false` and an `error`:

        ```json
        %s
        ```

        The codes are listed in the [error reference](errors.md).

        A screenshot is not sent as a `response` frame. It arrives as a `binary-header` text frame
        followed at once by one binary frame holding the raw PNG bytes (not base64). `length` and
        `sha256` describe those bytes. A PNG over the server's frame limit is answered with a
        `screenshot_too_large` error instead.

        ```json
        %s
        ```

        - A connection is bound to at most one session, by `session.create` or `session.attach`. Both
          answer `already_bound` on a bound connection. Operations that need a session act on the
          bound one and answer `session_not_bound` without it.
        - When the bound session ends any other way (a time limit, REST, another connection), the
          connection is unbound without notice, and `session.create` and `session.attach` work again.
          If a time limit ended it, commands that need a session answer `session_expired` until then.
        - Each caller may send a limited number of commands per minute. When the limit is enforced, a
          command over it answers `rate_limited` without running, and `details.retry_after_seconds`
          says when to retry. The connection stays open and bound.
        - Using another caller's session closes the connection with code 4403 and no response frame.
        - The server also sends unsolicited frames of type `event`.
        - Fields whose value is `null` are left out of responses. Unknown `params` fields are ignored.
        - Enum values in requests ignore case. Responses spell them as listed under
          [Response types](#response-types).
        - In a `validation_failed` error, `details.fields` names fields in camelCase (for example
          `elementHandle`), except `session_id` and `capture_id`.

        """
            .formatted(
                regenerateCommand,
                json(
                    new CommandFrame(
                        CommandFrame.TYPE,
                        "1",
                        "navigation.navigate",
                        mapper.createObjectNode().put("url", "https://example.com"))),
                json(ResponseFrame.success("1", Map.of("status", "LOADED"))),
                json(
                    ResponseFrame.failure(
                        "1",
                        new io.browserservice.api.dto.ErrorDetail(
                            "session_not_bound", "...", null, "..."))),
                json(BinaryHeaderFrame.of("2", "image/png", 48213, "..."))));
  }

  private void operation(StringBuilder out, CommandDescriptor<?> d) {
    out.append("\n## ").append(d.name()).append("\n\n");
    out.append("**Needs a session:** ")
        .append(
            switch (d.binding()) {
              case BOUND -> "yes.";
              case UNBOUND -> "no. The connection must not be bound yet, and is bound on success.";
              case ANY -> "no.";
            });
    if (SESSION_KIND.containsKey(d.name())) {
      out.append(' ').append(SESSION_KIND.get(d.name()));
    }
    out.append("\n\n**Response:** ").append(response(d)).append("\n\n");
    List<Property> fields = properties(d.requestType());
    if (fields.isEmpty()) {
      out.append("**Request fields:** none. `params` is ignored.\n");
      return;
    }
    out.append("| Request field | Type | Required | Description |\n|---|---|---|---|\n");
    for (Property p : fields) {
      String description =
          DESCRIPTIONS.getOrDefault(d.name() + "." + p.name(), description(p.field()));
      out.append("| `")
          .append(p.name())
          .append("` | ")
          .append(requestType(p.field()))
          .append(" | ")
          .append(p.required() ? "yes" : "no")
          .append(" | ")
          .append(description)
          .append(" |\n");
    }
  }

  private String response(CommandDescriptor<?> d) {
    Object result = result(d);
    if (result == null) {
      return "empty (no `result`)";
    }
    if (result instanceof DispatchResult.Binary binary) {
      return "binary `" + binary.mime() + "` (`binary-header` frame, then a binary frame)";
    }
    return link(result.getClass());
  }

  private void responseType(StringBuilder out, Class<?> type) {
    out.append("\n### ").append(type.getSimpleName()).append("\n\n");
    out.append("| Field | Type | Description |\n|---|---|---|\n");
    for (Property p : properties(type)) {
      out.append("| `")
          .append(p.name())
          .append("` | ")
          .append(responseFieldType(p.field()))
          .append(" | ")
          .append(description(p.field()))
          .append(" |\n");
    }
  }

  private String link(Class<?> type) {
    if (types.add(type)) {
      pendingTypes.add(type);
    }
    return "[" + type.getSimpleName() + "](#" + anchor(type.getSimpleName()) + ")";
  }

  private String requestType(Field field) {
    Class<?> type = field.getType();
    if (type.isEnum()) {
      return "string: " + codes(requestValues(type));
    }
    Min min = field.getAnnotation(Min.class);
    return scalar(type) + (min == null ? "" : ", at least " + min.value());
  }

  private String responseFieldType(Field field) {
    Class<?> type = field.getType();
    if (type.isEnum()) {
      return "string: "
          + codes(
              Arrays.stream(type.getEnumConstants())
                  .map(c -> mapper.convertValue(c, String.class))
                  .toList());
    }
    if (type.isRecord()) {
      return link(type);
    }
    return scalar(type);
  }

  private static String scalar(Class<?> type) {
    if (type == String.class) {
      return "string";
    }
    if (type == UUID.class) {
      return "string (UUID)";
    }
    if (type == Instant.class) {
      return "string (ISO-8601 instant)";
    }
    if (type == boolean.class || type == Boolean.class) {
      return "boolean";
    }
    if (type == int.class || type == Integer.class || type == long.class || type == Long.class) {
      return "integer";
    }
    if (type == double.class || type == Double.class) {
      return "number";
    }
    if (type == List.class) {
      return "array";
    }
    if (type == Map.class) {
      return "object";
    }
    if (type == Object.class) {
      return "any JSON value";
    }
    throw new IllegalStateException("no wire type for " + type + "; add it to WsReference");
  }

  private static String description(Field field) {
    Schema schema = field.getAnnotation(Schema.class);
    return schema == null
        ? ""
        : schema.description().replace("/element/find", "`element.find`").replace("|", "\\|");
  }

  private static String ignoredEncoding() {
    return "Ignored: the screenshot is always sent as a binary frame";
  }

  private static String codes(List<String> values) {
    return values.stream().map(v -> "`" + v + "`").collect(Collectors.joining(", "));
  }

  private static String anchor(String heading) {
    return heading.toLowerCase(java.util.Locale.ROOT).replace(".", "");
  }

  private String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
}
