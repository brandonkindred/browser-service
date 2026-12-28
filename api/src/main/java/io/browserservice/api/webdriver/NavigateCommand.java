package io.browserservice.api.webdriver;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * Recognises the W3C "Navigate To" command ({@code POST /session/{id}/url}) as the grid and its
 * drivers read it. The navigation policy only holds if the proxy and the grid agree on which
 * requests navigate, and where to.
 */
final class NavigateCommand {

  // Drivers may read a repeated key or trailing content differently, so refuse both.
  private static final ObjectReader STRICT =
      new ObjectMapper()
          .reader()
          .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

  private NavigateCommand() {}

  /** Drivers skip empty path segments, so {@code url/} and {@code /url} navigate too. */
  static boolean matches(String method, String subPath) {
    if (!"POST".equalsIgnoreCase(method) || subPath == null) {
      return false;
    }
    List<String> segments =
        Arrays.stream(subPath.split("/"))
            .filter(segment -> !segment.isEmpty() && !".".equals(segment))
            .toList();
    return segments.size() == 1 && "url".equalsIgnoreCase(segments.get(0));
  }

  /** The {@code url} of a navigate body, or null if it cannot be read unambiguously. */
  static String url(byte[] body) {
    if (body == null || body.length == 0) {
      return null;
    }
    try {
      JsonNode url = STRICT.readTree(body).path("url");
      return url.isTextual() ? url.textValue() : null;
    } catch (IOException e) {
      return null;
    }
  }
}
