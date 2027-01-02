package io.browserservice.api.gateway;

import io.browserservice.api.context.CallContext;
import io.browserservice.api.dto.ErrorDetail;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.session.CallerId;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.UUID;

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

  /** Takes one command through the steps. The request context lasts until it is answered. */
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  public <R> void run(Origin origin, Exchange<R> exchange) {
    String requestId = UUID.randomUUID().toString();
    CallContext.open(
        CallContext.of(requestId)
            .authenticated(
                origin.caller(), origin.tokenId(), origin.clientIp(), origin.forwardedFor()));
    try {
      exchange.read();
      rateLimit.admit(origin.caller());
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
