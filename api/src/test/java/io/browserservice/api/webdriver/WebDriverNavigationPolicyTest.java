package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.audit.AuditOutcome;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.SessionAudit;
import io.browserservice.api.audit.WebDriverAudit;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.gateway.CommandRateLimit;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.container.ContainerRequestContext;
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
            new EngineProperties.SeleniumProps(replica.url(), 5000, 10000),
            null,
            null,
            null,
            new EngineProperties.SecurityProps(List.of()));
    DnsResolver dns =
        host ->
            new InetAddress[] {
              InetAddress.getByName(host.startsWith("internal") ? "127.0.0.1" : "8.8.8.8")
            };
    SessionRegistry registry = TestSessions.registry(props);
    service =
        new WebDriverProxyService(
            props,
            registry,
            TestSessions.gridLauncher(
                props, registry, new GridPool(props, 2, new SimpleMeterRegistry())),
            new NavigationPolicy(new UrlSafetyValidator(props, new SimpleMeterRegistry(), dns)),
            SeleniumCredentials.none(),
            TestSessions.noEvents(),
            TestSessions.gridLifecycle(registry));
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

  @ParameterizedTest
  @ValueSource(strings = {"url", "url/", "url//", "/url", "./url"})
  void blockedNavigationWritesOneBlockedEventAndKeepsTheRememberedUrl(String subPath) {
    WebDriverProxyResource resource = resource();
    resource.postSessionCommand(id, "url", bytes(ALLOWED));
    clearInvocations(audit);

    assertThatThrownBy(() -> resource.postSessionCommand(id, subPath, bytes(BLOCKED)))
        .isInstanceOf(SsrfBlockedException.class);

    verify(audit)
        .record(
            AuditType.NAVIGATE,
            "wd.url",
            AuditOutcome.BLOCKED,
            ALICE,
            id,
            "http://internal.example/",
            "LOOPBACK");
    verifyNoMoreInteractions(audit);
    assertThat(service.auditUrl(service.findSession(id).orElseThrow()))
        .isEqualTo("http://public.example/a");
  }

  private final SessionAudit audit = mock(SessionAudit.class);

  private WebDriverProxyResource resource() {
    WebDriverProxyResource resource = new WebDriverProxyResource();
    resource.proxyService = service;
    resource.commands =
        new WebDriverCommandRunner(
            service, audit, new WebDriverAudit(), new CommandGateway(mock(CommandRateLimit.class)));
    resource.requestContext = mock(ContainerRequestContext.class);
    when(resource.requestContext.getProperty(anyString())).thenReturn(ALICE);
    return resource;
  }

  @Test
  void ownershipIsCheckedBeforeTheUrl() {
    assertThatThrownBy(() -> service.forward("POST", id, "url", bytes(BLOCKED), BOB))
        .isInstanceOf(SessionForbiddenException.class);
  }
}
