package io.browserservice.api.gateway;

import io.browserservice.api.audit.AuditFailure;
import io.browserservice.api.context.CallContext;
import io.browserservice.api.dto.ErrorDetail;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.session.CallerId;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The steps every command goes through, in order: the request context is opened, the command is
 * read, the caller's rate limit is checked, the command runs, and a failure becomes an error.
 */
@ApplicationScoped
public class CommandGateway {

  private final CommandRateLimit rateLimit;

  /** Constructs the gateway. */
  @Inject
  public CommandGateway(CommandRateLimit rateLimit) {
    this.rateLimit = rateLimit;
  }

  /** What is known about who sends a command, before it is read. */
  public record Origin(CallerId caller, String tokenId, String clientIp, String forwardedFor) {}

  // The steps below are for REST and /wd/hub, whose filters run them one at a time, in the order
  // JAX-RS gives them: the caller's claims, then the rate limit, then the context.

  /** Refuses a request whose token does not name a caller, before anything reads its body. */
  public void identify(Surface surface, Supplier<CallerId> claims) {
    if (surface == Surface.REST) {
      claims.get();
    }
  }

  /** Counts a request against its caller's limit. */
  public void admit(Surface surface, Supplier<CallerId> claims) {
    rateLimit.admit(surface, claims);
  }

  /**
   * Adds what is now known about the sender to the open context. A {@code /wd/hub} caller comes
   * from its API key, a REST caller from its token, and other paths have none.
   *
   * @param surface null for a path that no surface serves
   */
  public void describe(Surface surface, Origin origin, Supplier<CallerId> claims) {
    CallerId caller = origin.caller();
    if (caller == null && surface == Surface.REST) {
      caller = claims.get();
    }
    CallContext.open(
        CallContext.current()
            .authenticated(caller, origin.tokenId(), origin.clientIp(), origin.forwardedFor()));
  }

  /**
   * Runs a command that is audited, and reports how it went. A failure is rethrown unchanged.
   *
   * @param failed told the outcome and reason of a command that threw
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  public <R> R audited(Supplier<R> command, Consumer<R> succeeded, Consumer<AuditFailure> failed) {
    R result;
    try {
      result = command.get();
    } catch (RuntimeException e) {
      failed.accept(AuditFailure.of(e));
      throw e;
    }
    succeeded.accept(result);
    return result;
  }

  /**
   * Takes one WebSocket command through the steps. The request context lasts until it is answered.
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  public <R> void run(Origin origin, Exchange<R> exchange) {
    String requestId = UUID.randomUUID().toString();
    CallContext.open(
        CallContext.of(requestId)
            .authenticated(
                origin.caller(), origin.tokenId(), origin.clientIp(), origin.forwardedFor()));
    try {
      exchange.read();
      rateLimit.admit(Surface.WEB_SOCKET, origin::caller);
      exchange.answer(exchange.execute());
    } catch (SessionForbiddenException refusal) {
      exchange.forbid(refusal);
    } catch (Throwable t) {
      exchange.fail(ErrorMapper.map(t, requestId).body());
    } finally {
      CallContext.close();
    }
  }

  /** The error for a command refused before it could be taken through the steps. */
  public ErrorDetail refusal(Exception reason) {
    return ErrorMapper.map(reason, UUID.randomUUID().toString()).body();
  }
}
