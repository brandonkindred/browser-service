package io.browserservice.api.openapi;

import static org.junit.jupiter.api.Assertions.fail;

import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Fails when the committed {@code openapi/generated.yaml} no longer describes the API that
 * smallrye-openapi generates from the code. Formatting and ordering are ignored; see {@link
 * OpenApiDocuments}.
 *
 * <p>Run with {@code -Dopenapi.update=true} to rewrite the committed file.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class SpecExportTest {

  private static final String SPEC_PATH = "openapi/generated.yaml";
  private static final String UPDATE_PROPERTY = "openapi.update";
  private static final String UPDATE_COMMAND =
      "./mvnw -B test -pl api -am -Dtest=SpecExportTest -Dsurefire.failIfNoSpecifiedTests=false -D"
          + UPDATE_PROPERTY
          + "=true";
  private static final int MAX_REPORTED = 40;

  @Test
  void committedOpenApiSpecMatchesCurrent() throws IOException {
    Map<String, Object> current = OpenApiDocuments.served();
    Path committed = resolveCommittedPath();

    if (Boolean.getBoolean(UPDATE_PROPERTY)) {
      Files.writeString(committed, OpenApiDocuments.toYaml(current), StandardCharsets.UTF_8);
      return;
    }

    String howToUpdate =
        "Update it from the repository root and commit the result:\n  " + UPDATE_COMMAND;
    if (!Files.exists(committed)) {
      fail(SPEC_PATH + " is missing. " + howToUpdate);
    }
    List<String> differences =
        OpenApiDocuments.differences(
            OpenApiDocuments.parse(Files.readString(committed, StandardCharsets.UTF_8)), current);
    if (!differences.isEmpty()) {
      fail(
          SPEC_PATH
              + " is out of date. "
              + howToUpdate
              + "\n"
              + differences.size()
              + " difference(s):\n  "
              + String.join(
                  "\n  ", differences.subList(0, Math.min(MAX_REPORTED, differences.size()))));
    }
  }

  private static Path resolveCommittedPath() {
    Path cwd = Path.of("").toAbsolutePath();
    Path parent = cwd.getParent();
    Path name = cwd.getFileName();
    boolean inModule = parent != null && name != null && "api".equals(name.toString());
    return (inModule ? parent : cwd).resolve(SPEC_PATH);
  }
}
