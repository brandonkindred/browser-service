package io.browserservice.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Fails when {@code docs/errors.md} no longer matches {@link ErrorCode}, or when the README or a
 * page in {@code docs/} names an error that does not exist.
 *
 * <p>Run with {@code -Derrordocs.update=true} to rewrite the error reference.
 *
 * <p>Three things are read as error codes: a snake_case word alone in backticks, the word after a
 * 4xx or 5xx status, and the value of a JSON {@code "code"}.
 */
class ErrorDocsTest {

  private static final String UPDATE_PROPERTY = "errordocs.update";
  private static final String UPDATE_COMMAND =
      "./mvnw -B test -pl api -am -Dtest=ErrorDocsTest -Dsurefire.failIfNoSpecifiedTests=false -D"
          + UPDATE_PROPERTY
          + "=true";

  /**
   * Names the docs put in backticks that are not error codes: request and response fields, log and
   * database columns, and Terraform names. Add a new one here.
   */
  private static final Set<String> OTHER_NAMES =
      Set.of(
          "absolute_ttl_seconds",
          "api_key",
          "browser_service_image",
          "browser_service_max_instances",
          "browser_service_min_instances",
          "browser_sessions",
          "browser_type",
          "caller_id",
          "capture_id",
          "client_ip",
          "contains_pii",
          "created_at",
          "current_url",
          "deletion_protection",
          "dr_region",
          "dr_selenium_min_instances",
          "egress_allowed_domains",
          "element_handle",
          "enable_egress_proxy",
          "event_type",
          "expires_at",
          "forwarded_for",
          "github_repository",
          "idle_ttl_seconds",
          "image_base64",
          "include_source",
          "insert_id",
          "last_used_at",
          "lb_domains",
          "log_connections",
          "owner_id",
          "request_id",
          "scroll_offset",
          "selenium_image",
          "selenium_instance_count",
          "session_id",
          "session_kind",
          "target_url",
          "tenant_id",
          "time_rotating",
          "timeout_ms");

  private static final Pattern BACKTICKED_NAME = Pattern.compile("`([a-z0-9]+(?:_[a-z0-9]+)+)`");

  /** A status, then a word with an underscore in plain text, or any word inside backticks. */
  private static final Pattern STATUS_AND_CODE =
      Pattern.compile(
          "\\b([45]\\d\\d)(?:[ \\t]+\\(?|[ \\t]*`[ \\t]*`)([a-z]+(?:_[a-z]+)+)\\b"
              + "|`([45]\\d\\d) ([a-z_]+)`");

  private static final Pattern JSON_CODE = Pattern.compile("\"code\"\\s*:\\s*\"([a-z_]+)\"");

  private static final Map<String, ErrorCode> CODES =
      Arrays.stream(ErrorCode.values())
          .collect(Collectors.toMap(ErrorCode::getCode, Function.identity()));

  @Test
  void errorReferenceMatchesTheCodes() throws IOException {
    Path committed = root().resolve("docs/errors.md");
    if (Boolean.getBoolean(UPDATE_PROPERTY)) {
      Files.writeString(committed, render(), StandardCharsets.UTF_8);
    }
    assertThat(Files.readString(committed, StandardCharsets.UTF_8).lines())
        .as("docs/errors.md is out of date. From the repository root run:%n  %s", UPDATE_COMMAND)
        .containsExactlyElementsOf(render().lines().toList());
  }

  @Test
  void docsNameOnlyErrorsThatExist() throws IOException {
    List<Path> pages = new ArrayList<>(List.of(root().resolve("README.md")));
    try (Stream<Path> docs = Files.walk(root().resolve("docs"))) {
      docs.filter(page -> page.toString().endsWith(".md")).forEach(pages::add);
    }
    List<String> wrong = new ArrayList<>();
    for (Path page : pages) {
      for (String problem : problems(Files.readString(page, StandardCharsets.UTF_8))) {
        wrong.add(root().relativize(page) + ": " + problem);
      }
    }
    assertThat(wrong).isEmpty();
  }

  @Test
  void wrongCodesAreFound() {
    assertThat(problems("fails with `sesion_busy`")).hasSize(1);
    assertThat(problems("# -> 400  (caller_unidentified)")).hasSize(1);
    assertThat(problems("| `410 sesion_expired` |")).hasSize(1);
    assertThat(problems("answers `403 forbiden`")).hasSize(1);
    assertThat(problems("{\"code\":\"no_such_code\"}")).hasSize(1);
    assertThat(problems("answers `404 session_expired`"))
        .containsExactly("session_expired is 410, not 404");
    assertThat(problems("`410 session_expired`, `session_id`, after 500 ms with `429`")).isEmpty();
  }

  private static List<String> problems(String text) {
    List<String> problems = new ArrayList<>();
    Matcher name = BACKTICKED_NAME.matcher(text);
    while (name.find()) {
      if (!CODES.containsKey(name.group(1)) && !OTHER_NAMES.contains(name.group(1))) {
        problems.add("no error code " + name.group(1));
      }
    }
    Matcher json = JSON_CODE.matcher(text);
    while (json.find()) {
      if (!CODES.containsKey(json.group(1))) {
        problems.add("no error code " + json.group(1));
      }
    }
    Matcher pair = STATUS_AND_CODE.matcher(text);
    while (pair.find()) {
      int status = Integer.parseInt(pair.group(1) == null ? pair.group(3) : pair.group(1));
      String word = pair.group(1) == null ? pair.group(4) : pair.group(2);
      ErrorCode code = CODES.get(word);
      if (code == null) {
        problems.add("no error code " + word);
      } else if (code.getHttpStatus().getStatusCode() != status) {
        problems.add(word + " is " + code.getHttpStatus().getStatusCode() + ", not " + status);
      }
    }
    return problems;
  }

  private static String render() {
    String rows =
        Arrays.stream(ErrorCode.values())
            .sorted(
                Comparator.comparingInt((ErrorCode c) -> c.getHttpStatus().getStatusCode())
                    .thenComparing(ErrorCode::getCode))
            .map(
                c ->
                    "| `%s` | %d | %s |"
                        .formatted(c.getCode(), c.getHttpStatus().getStatusCode(), c.getMeaning()))
            .collect(Collectors.joining("\n"));
    String page =
        """
        <!-- Generated from ErrorCode by ErrorDocsTest. Do not edit by hand. -->

        # Error reference

        Regenerate this page from the repository root after changing an error:

        ```bash
        %s
        ```

        A failed `/v1` request answers with the status below and this body:

        ```json
        {"error":{"code":"session_not_found","message":"...","request_id":"..."}}
        ```

        A failed WebSocket command carries the same `error` object. It has no HTTP status.

        | Code | Status | Meaning |
        |---|---|---|
        %s
        """;
    return page.formatted(UPDATE_COMMAND, rows);
  }

  private static Path root() {
    Path cwd = Path.of("").toAbsolutePath();
    return cwd.endsWith("api") ? cwd.getParent() : cwd;
  }
}
