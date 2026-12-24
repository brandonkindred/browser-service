package io.browserservice.api.openapi;

import static io.restassured.RestAssured.given;

import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Exports the OpenAPI spec that Quarkus generates from the controller annotations to {@code
 * openapi/generated.yaml} and enforces that the committed copy matches.
 *
 * <p>Regenerate with the command in {@link #UPDATE_COMMAND}.
 *
 * <p>The fetched spec is canonicalized (maps deep-sorted) before writing or comparing so that
 * non-deterministic map ordering in the generator doesn't cause spurious diffs.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class SpecExportTest {

  private static final String SPEC_PATH = "openapi/generated.yaml";
  private static final String UPDATE_PROPERTY = "openapi.update";

  // -am: the engine module is a snapshot, so it has to be built in the same run.
  private static final String UPDATE_COMMAND =
      "./mvnw test -pl api -am -Dtest=SpecExportTest -Dsurefire.failIfNoSpecifiedTests=false -D"
          + UPDATE_PROPERTY
          + "=true";

  @Test
  void committedOpenApiSpecMatchesCurrent() throws Exception {
    String current = canonicalize(fetchSpec());

    Path committed = resolveCommittedPath();
    boolean update = Boolean.getBoolean(UPDATE_PROPERTY);

    if (update || !Files.exists(committed)) {
      Files.createDirectories(committed.getParent());
      Files.writeString(committed, current, StandardCharsets.UTF_8);
      if (!update) {
        Assertions.fail(
            "committed "
                + SPEC_PATH
                + " was missing; wrote current spec. "
                + "Re-run the build to verify.");
      }
      return;
    }

    String onDisk = canonicalize(Files.readString(committed, StandardCharsets.UTF_8));
    Assertions.assertEquals(
        onDisk, current, SPEC_PATH + " is out of date. Regenerate with: " + UPDATE_COMMAND);
  }

  /** The YAML document the running application serves. */
  static String fetchSpec() {
    byte[] body = given().when().get("/v3/api-docs").then().statusCode(200).extract().asByteArray();
    return new String(body, StandardCharsets.UTF_8);
  }

  @SuppressWarnings("unchecked")
  private static String canonicalize(String yaml) {
    Yaml loader = new Yaml();
    Object root = loader.load(yaml);
    Map<String, Object> sorted = (Map<String, Object>) sortMaps(root);
    // The generator lists tags in class-scan order, which can differ between machines.
    ((List<Map<String, Object>>) sorted.get("tags"))
        .sort(Comparator.comparing(tag -> (String) tag.get("name")));

    DumperOptions opts = new DumperOptions();
    opts.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
    opts.setIndent(2);
    opts.setSplitLines(false);
    Yaml dumper = new Yaml(opts);
    return dumper.dump(sorted);
  }

  @SuppressWarnings("unchecked")
  private static Object sortMaps(Object node) {
    if (node instanceof Map<?, ?> map) {
      TreeMap<String, Object> sorted = new TreeMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        sorted.put(String.valueOf(entry.getKey()), sortMaps(entry.getValue()));
      }
      return sorted;
    }
    if (node instanceof List<?> list) {
      List<Object> copy = new ArrayList<>(list.size());
      for (Object item : list) {
        copy.add(sortMaps(item));
      }
      return copy;
    }
    return node;
  }

  private static Path resolveCommittedPath() {
    Path cwd = Path.of("").toAbsolutePath();
    Path sibling = cwd.getParent() == null ? null : cwd.getParent().resolve(SPEC_PATH);
    if (cwd.getFileName() != null
        && "api".equals(cwd.getFileName().toString())
        && sibling != null) {
      return sibling;
    }
    return cwd.resolve(SPEC_PATH);
  }
}
