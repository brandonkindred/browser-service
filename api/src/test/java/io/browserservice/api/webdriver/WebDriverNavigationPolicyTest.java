package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.SessionRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebDriverNavigationPolicyTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");
  private static final String ALLOWED = "{ \"url\" : \"http://public.example/a\" }";
  private static final String BLOCKED = "{\"url\":\"http://internal.example/\"}";

  private WebDriverProxyLeaseTest.Replica replica;
  private WebDriverProxyService service;
  private String id;

  @BeforeEach
  void setUp() throws IOException {
    replica = new WebDriverProxyLeaseTest.Replica();
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(60, 60, 2, 1000),
            new EngineProperties.SeleniumProps(replica.url(), 5000, 10000, 0, false, 0),
            null,
            null,
            null,
            new EngineProperties.SecurityProps(List.of()));
    DnsResolver dns =
        host ->
            new InetAddress[] {
              InetAddress.getByName(host.startsWith("internal") ? "127.0.0.1" : "8.8.8.8")
            };
    service =
        new WebDriverProxyService(
            props,
            new SessionRegistry(props),
            new GridPool(props, 2, new SimpleMeterRegistry()),
            new NavigationPolicy(new UrlSafetyValidator(props, new SimpleMeterRegistry(), dns)));
    id =
        WebDriverProxyService.extractSessionId(
            service.createSession(bytes("{\"capabilities\":{}}"), ALICE).body());
  }

  @AfterEach
  void tearDown() {
    replica.stop();
  }

  private static byte[] bytes(String body) {
    return body.getBytes(StandardCharsets.UTF_8);
  }

  private ProxyResponse post(String subPath, String body) {
    return service.forward("POST", id, subPath, bytes(body), ALICE);
  }

  @Test
  void allowedUrlIsForwardedWithTheOriginalBody() {
    post("url", ALLOWED);

    assertThat(replica.commands).containsExactly("POST /session/" + id + "/url " + ALLOWED);
  }

  @ParameterizedTest
  @ValueSource(strings = {"url", "url/", "url//", "/url", "./url", "url/.", "URL"})
  void blockedUrlIsNotForwardedForAnySpellingOfTheCommand(String subPath) {
    assertThatThrownBy(() -> post(subPath, BLOCKED))
        .isInstanceOfSatisfying(
            SsrfBlockedException.class,
            e -> {
              assertThat(e.getHttpStatus().getStatusCode()).isEqualTo(400);
              assertThat(e.getCode()).isEqualTo("ssrf_blocked");
            });
    assertThat(replica.commands).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"url?a=1", "url#a", "u%72l", "url%2F", "url;a=1", "url\\"})
  void pathsThatTheGridCouldReadDifferentlyAreRejected(String subPath) {
    assertThatThrownBy(() -> post(subPath, BLOCKED)).isInstanceOf(ValidationFailedException.class);
    assertThat(replica.commands).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "not json",
        "[]",
        "{}",
        "{\"url\":null}",
        "{\"url\":1}",
        "{\"url\":\"http://internal.example/\",\"url\":\"http://public.example/\"}",
        "{\"url\":\"http://public.example/\"} {\"url\":\"http://internal.example/\"}"
      })
  void navigateBodyWithoutOneReadableUrlIsRejected(String body) {
    assertThatThrownBy(() -> post("url", body)).isInstanceOf(ValidationFailedException.class);
    assertThat(replica.commands).isEmpty();
  }

  @Test
  void otherCommandsAreNotChecked() {
    post("execute/sync", BLOCKED);
    post("element/abc/click", "{}");
    service.forward("GET", id, "url", null, ALICE);

    assertThat(replica.commands).hasSize(3);
  }

  @Test
  void ownershipIsCheckedBeforeTheUrl() {
    assertThatThrownBy(() -> service.forward("POST", id, "url", bytes(BLOCKED), BOB))
        .isInstanceOf(SessionForbiddenException.class);
  }
}
