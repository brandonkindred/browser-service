package io.browserservice.api.openapi;

import static io.restassured.RestAssured.given;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Loads, normalizes and compares OpenAPI documents. Normalizing removes differences that carry no
 * meaning (formatting, map key order, order of set-like lists) and keeps everything else.
 */
final class OpenApiDocuments {

  static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace");

  /** Keys whose list value is a set in OpenAPI, so element order means nothing. */
  private static final Set<String> UNORDERED_LISTS =
      Set.of("allOf", "anyOf", "enum", "oneOf", "parameters", "required", "security", "tags");

  private OpenApiDocuments() {}

  /** The normalized document served by the running application. */
  static Map<String, Object> served() {
    return parse(
        given()
            .queryParam("format", "json")
            .when()
            .get("/v3/api-docs")
            .then()
            .statusCode(200)
            .extract()
            .asString());
  }

  /** Parses YAML (or JSON) and normalizes it. */
  static Map<String, Object> parse(String document) {
    Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(document);
    return asMap(normalize(null, root));
  }

  static String toYaml(Map<String, Object> document) {
    DumperOptions options = new DumperOptions();
    options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
    options.setSplitLines(false);
    options.setLineBreak(DumperOptions.LineBreak.UNIX);
    return new Yaml(options).dump(document);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> asMap(Object node) {
    return node == null ? Map.of() : (Map<String, Object>) node;
  }

  /** One line per difference, each naming where in the document it is. */
  static List<String> differences(Object committed, Object current) {
    List<String> found = new ArrayList<>();
    compare("", committed, current, found);
    return found;
  }

  private static void compare(String at, Object committed, Object current, List<String> found) {
    if (Objects.equals(committed, current)) {
      return;
    }
    if (committed instanceof Map<?, ?> before && current instanceof Map<?, ?> after) {
      Set<Object> keys = new LinkedHashSet<>(before.keySet());
      keys.addAll(after.keySet());
      for (Object key : keys) {
        String child = at + " > " + key;
        if (!before.containsKey(key)) {
          found.add("only in code:" + child);
        } else if (!after.containsKey(key)) {
          found.add("only in committed file:" + child);
        } else {
          compare(child, before.get(key), after.get(key), found);
        }
      }
      return;
    }
    found.add("changed:" + at + ": committed=" + committed + " code=" + current);
  }

  private static Object normalize(String key, Object node) {
    if (node instanceof Map<?, ?> map) {
      Map<String, Object> sorted = new TreeMap<>();
      map.forEach((k, v) -> sorted.put(String.valueOf(k), normalize(String.valueOf(k), v)));
      return sorted;
    }
    if (node instanceof List<?> list) {
      List<Object> copy = new ArrayList<>(list.size());
      list.forEach(item -> copy.add(normalize(null, item)));
      if (key != null && UNORDERED_LISTS.contains(key)) {
        copy.sort(Comparator.comparing(OpenApiDocuments::sortKey));
      }
      return copy;
    }
    return node;
  }

  /** Parameters sort by location and name, tags by name, anything else by its normalized text. */
  private static String sortKey(Object item) {
    if (item instanceof Map<?, ?> map && map.containsKey("name")) {
      return map.get("name") + " " + map.get("in");
    }
    return String.valueOf(item);
  }
}
