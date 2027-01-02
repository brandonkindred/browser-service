package io.browserservice.api.webdriver;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.browserservice.api.audit.AuditOutcome;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.SessionAudit;
import io.browserservice.api.audit.WebDriverAudit;
import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.session.CallerId;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;

/**
 * Runs {@code /wd/hub} commands through the {@link CommandGateway}: which of them are audited, what
 * is recorded, and the order audited commands of one session run in.
 */
@ApplicationScoped
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "The collaborators are injected beans, shared by design.")
public class WebDriverCommandRunner {

  private final WebDriverProxyService proxyService;
  private final SessionAudit audit;
  private final WebDriverAudit commands;
  private final CommandGateway gateway;

  /** Constructs the runner. */
  @Inject
  public WebDriverCommandRunner(
      WebDriverProxyService proxyService,
      SessionAudit audit,
      WebDriverAudit commands,
      CommandGateway gateway) {
    this.proxyService = proxyService;
    this.audit = audit;
    this.commands = commands;
    this.gateway = gateway;
  }

  /** Creates a session, recording how that went. */
  ProxyResponse create(byte[] body, CallerId caller) {
    return gateway.audited(
        () -> proxyService.createSession(body, caller),
        response -> {
          boolean created = response.statusCode() < 300;
          recordCreate(
              created ? AuditOutcome.SUCCESS : AuditOutcome.FAILURE,
              caller,
              created ? WebDriverProxyService.extractSessionId(response.body()) : null,
              created ? null : "http_" + response.statusCode());
        },
        failure -> recordCreate(failure.outcome(), caller, null, failure.reason()));
  }

  private void recordCreate(
      AuditOutcome outcome, CallerId caller, String sessionId, String reason) {
    audit.record(AuditType.CREATE, "wd.session.create", outcome, caller, sessionId, null, reason);
  }

  /** Forwards a session command, recording it if it is one that is audited. */
  ProxyResponse forward(
      String method, String sessionId, String subPath, byte[] body, CallerId caller) {
    // Spellings such as url/ navigate too, so they are audited as the same command.
    Optional<WebDriverAudit.Command> command =
        commands.classify(method, NavigateCommand.matches(method, subPath) ? "url" : subPath);
    if (command.isEmpty()) {
      return proxyService.forward(method, sessionId, subPath, body, caller);
    }
    // Looked up before forwarding: a DELETE removes the session. Only the owner's events may read
    // or change the URL it remembers.
    WebDriverSession session = proxyService.findOwnedSession(sessionId, caller).orElse(null);
    // Audited commands of a session run one at a time. Closing does not wait for them.
    if (session == null || command.get().type() == AuditType.CLOSE) {
      return forwardAndRecord(command.get(), session, method, sessionId, subPath, body, caller);
    }
    session.auditLock().lock();
    try {
      return forwardAndRecord(command.get(), session, method, sessionId, subPath, body, caller);
    } finally {
      session.auditLock().unlock();
    }
  }

  private ProxyResponse forwardAndRecord(
      WebDriverAudit.Command command,
      WebDriverSession session,
      String method,
      String sessionId,
      String subPath,
      byte[] body,
      CallerId caller) {
    boolean navigation = NavigateCommand.matches(method, subPath);
    String url =
        navigation
            ? NavigateCommand.url(body)
            : session == null ? null : proxyService.auditUrl(session);
    return gateway.audited(
        () -> proxyService.forward(method, sessionId, subPath, body, caller),
        response -> {
          // The service records the close, once, when it removes the session.
          if (command.type() == AuditType.CLOSE
              && WebDriverProxyService.confirmsDelete(response.statusCode())) {
            return;
          }
          boolean ok = response.statusCode() < 400;
          if (ok && navigation && session != null) {
            proxyService.auditUrl(session, url);
          }
          record(
              command,
              ok ? AuditOutcome.SUCCESS : AuditOutcome.FAILURE,
              caller,
              sessionId,
              url,
              ok ? null : "http_" + response.statusCode());
        },
        failure -> record(command, failure.outcome(), caller, sessionId, url, failure.reason()));
  }

  private void record(
      WebDriverAudit.Command command,
      AuditOutcome outcome,
      CallerId caller,
      String sessionId,
      String url,
      String reason) {
    audit.record(command.type(), command.action(), outcome, caller, sessionId, url, reason);
  }
}
