package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.browserservice.api.audit.AuditOutcome;
import io.browserservice.api.audit.SessionAudit;
import io.browserservice.api.audit.V1AuditProbe;
import io.browserservice.api.audit.WebDriverAudit;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.gateway.CommandRateLimit;
import io.browserservice.api.security.SsrfBlockReason;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.session.CallerId;
import jakarta.ws.rs.container.ContainerRequestContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The same failure, audited through {@code /v1} and through {@code /wd/hub}. */
class AuditParityTest {

  static Stream<RuntimeException> failures() {
    return Stream.of(
        new SessionForbiddenException(UUID.randomUUID()),
        new SsrfBlockedException(SsrfBlockReason.values()[0]),
        new UpstreamUnavailableException("grid is down"),
        new IllegalStateException("unexpected"));
  }

  private record Recorded(AuditOutcome outcome, String reason) {}

  private final List<Recorded> events = new ArrayList<>();
  private final SessionAudit audit = mock(SessionAudit.class);

  @ParameterizedTest
  @MethodSource("failures")
  void bothSurfacesRecordTheSameOutcomeAndReason(RuntimeException failure) {
    doAnswer(call -> events.add(new Recorded(call.getArgument(2), call.getArgument(6))))
        .when(audit)
        .record(any(), any(), any(), any(), any(), any(), any());

    V1AuditProbe.fail(audit, failure);
    WebDriverProxyResource resource = resource(failure);
    assertThatThrownBy(() -> resource.postSessionCommand("id", "url", new byte[0]))
        .isSameAs(failure);
    assertThatThrownBy(() -> resource.createSession(new byte[0])).isSameAs(failure);

    assertThat(events).hasSize(3).containsOnly(events.get(0));
  }

  private WebDriverProxyResource resource(RuntimeException failure) {
    WebDriverProxyService service = mock(WebDriverProxyService.class);
    when(service.findSession(any())).thenReturn(Optional.empty());
    when(service.forward(any(), any(), any(), any(), any())).thenThrow(failure);
    when(service.createSession(any(), any())).thenThrow(failure);
    ContainerRequestContext request = mock(ContainerRequestContext.class);
    when(request.getProperty(WebDriverCallerHolder.REQUEST_ATTRIBUTE))
        .thenReturn(CallerId.of("t", "bob"));
    WebDriverProxyResource resource = new WebDriverProxyResource();
    resource.proxyService = service;
    resource.commands =
        new WebDriverCommandRunner(
            service, audit, new WebDriverAudit(), new CommandGateway(mock(CommandRateLimit.class)));
    resource.requestContext = request;
    return resource;
  }
}
