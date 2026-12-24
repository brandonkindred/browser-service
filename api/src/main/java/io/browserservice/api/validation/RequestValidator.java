package io.browserservice.api.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.PropertyNamingStrategies.NamingBase;
import io.browserservice.api.error.ValidationFailedException;
import jakarta.inject.Singleton;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The request validation shared by the REST controllers and the WebSocket API, so that the same
 * invalid request is rejected with the same error code and the same {@code details.fields} names.
 *
 * <p>A field is named by its full path inside the request (for example {@code viewport.width}).
 * Rules that depend on more than the request shape (such as "{@code percent} is required for {@code
 * DOWN_PERCENT}") live in the services, which both APIs call.
 */
@Singleton
public class RequestValidator {

  private static final NamingBase SNAKE_CASE = (NamingBase) PropertyNamingStrategies.SNAKE_CASE;

  private final Validator validator;
  private final ObjectReader reader;

  /** Constructs the validator over the application's bean validator and JSON mapper. */
  public RequestValidator(Validator validator, ObjectMapper mapper) {
    this.validator = validator;
    this.reader = mapper.reader();
  }

  /** Returns {@code request} if it is present and satisfies its constraints. */
  public <T> T validate(T request) {
    if (request == null) {
      throw new ValidationFailedException("request parameters are required");
    }
    Set<ConstraintViolation<T>> violations = validator.validate(request);
    if (!violations.isEmpty()) {
      Map<String, String> fields =
          violations.stream()
              .collect(
                  Collectors.toMap(
                      v -> v.getPropertyPath().toString(),
                      v -> v.getMessage() == null ? "invalid" : v.getMessage(),
                      (a, b) -> a));
      throw new ValidationFailedException("request validation failed", Map.of("fields", fields));
    }
    return request;
  }

  /**
   * Reads WebSocket {@code params} into {@code type} and validates the result. {@code UUID}
   * components are checked first so that a bad identifier is reported by its field name.
   */
  public <T> T parse(JsonNode params, Class<T> type) {
    for (RecordComponent component : type.getRecordComponents()) {
      if (component.getType() == UUID.class) {
        String field = SNAKE_CASE.translate(component.getName());
        JsonNode node = params.get(field);
        uuid(node != null && node.isTextual() ? node.asText() : null, field);
      }
    }
    T request;
    try {
      request = reader.treeToValue(params, type);
    } catch (IOException | IllegalArgumentException e) {
      throw new ValidationFailedException("malformed params: " + firstLine(e), e);
    }
    return validate(request);
  }

  /** Parses an identifier that a client supplied as text. */
  public UUID uuid(String value, String field) {
    String problem = field + " is required";
    if (value != null && !value.isBlank()) {
      try {
        return UUID.fromString(value);
      } catch (IllegalArgumentException e) {
        problem = field + " must be a UUID";
      }
    }
    throw new ValidationFailedException(
        problem, Map.of("fields", Map.of(field, "must be a UUID string")));
  }

  private static String firstLine(Throwable t) {
    String message = t.getMessage();
    if (message == null) {
      return t.getClass().getSimpleName();
    }
    int newline = message.indexOf('\n');
    return newline > 0 ? message.substring(0, newline) : message;
  }
}
