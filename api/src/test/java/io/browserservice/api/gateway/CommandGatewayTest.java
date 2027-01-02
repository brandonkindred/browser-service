package io.browserservice.api.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import io.browserservice.api.context.CallContext;
import io.browserservice.api.dto.ErrorDetail;
import io.browserservice.api.error.ErrorCode;
import io.browserservice.api.error.RateLimitExceededException;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.session.CallerId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CommandGatewayTest {

  private final CallerId alice = CallerId.of("acme", "alice");
  private final CommandGateway.Origin origin =
      new CommandGateway.Origin(alice, "jti", "10.0.0.1", null);
  private final List<String> steps = new ArrayList<>();
  private final List<ErrorDetail> errors = new ArrayList<>();
  private final CommandRateLimit rateLimit = mock(CommandRateLimit.class);
  private final CommandGateway gateway = new CommandGateway(rateLimit);

  private class Probe implements Exchange<String> {
    Exception unreadable;
    Exception failure;

    @Override
    public void read() throws Exception {
      step("read");
      if (unreadable != null) {
        throw unreadable;
      }
    }

    @Override
    public String execute() throws Exception {
      step("execute");
      if (failure != null) {
        throw failure;
      }
      return "done";
    }

    @Override
    public void answer(String result) {
      step("answer " + result);
    }

    @Override
    public void fail(ErrorDetail error) {
      step("fail");
      errors.add(error);
    }

    @Override
    public void forbid(SessionForbiddenException refusal) {
      step("forbid");
    }
  }

  /** Notes a step, and that it ran inside the caller's request context. */
  private void step(String name) {
    assertThat(CallContext.current().caller()).isEqualTo(alice);
    steps.add(name);
  }

  private void run(Probe probe) {
    doAnswer(
            call -> {
              step("admit");
              return null;
            })
        .when(rateLimit)
        .admit(eq(Surface.WEB_SOCKET), any());
    gateway.run(origin, probe);
    assertThat(CallContext.current()).isNull();
  }

  @Test
  void readsThenAdmitsThenExecutesThenAnswers() {
    run(new Probe());

    assertThat(steps).containsExactly("read", "admit", "execute", "answer done");
  }

  @Test
  void anUnreadableCommandIsNotCountedAgainstTheLimit() {
    Probe probe = new Probe();
    probe.unreadable = new ValidationFailedException("malformed");

    run(probe);

    assertThat(steps).containsExactly("read", "fail");
    assertThat(errors.get(0).code()).isEqualTo(ErrorCode.VALIDATION_FAILED.getCode());
  }

  @Test
  void nothingRunsOverTheLimit() {
    doThrow(new RateLimitExceededException(3)).when(rateLimit).admit(any(), any());

    gateway.run(origin, new Probe());

    assertThat(steps).containsExactly("read", "fail");
    assertThat(errors.get(0).code()).isEqualTo(ErrorCode.RATE_LIMITED.getCode());
  }

  @Test
  void anotherCallersSessionIsForbiddenRatherThanFailed() {
    Probe probe = new Probe();
    probe.failure = new SessionForbiddenException(UUID.randomUUID());

    run(probe);

    assertThat(steps).containsExactly("read", "admit", "execute", "forbid");
  }

  @Test
  void anyOtherFailureIsMapped() {
    Probe probe = new Probe();
    probe.failure = new IllegalStateException("secret detail");

    run(probe);

    assertThat(steps).containsExactly("read", "admit", "execute", "fail");
    assertThat(errors.get(0).code()).isEqualTo(ErrorCode.INTERNAL_ERROR.getCode());
    assertThat(errors.get(0).message()).doesNotContain("secret");
  }

  @Test
  void anAuditedCommandReportsItsResultOrItsFailure() {
    assertThat(gateway.<String>audited(() -> "done", steps::add, failure -> steps.add("failed")))
        .isEqualTo("done");

    IllegalStateException broken = new IllegalStateException("broken");
    assertThatThrownBy(
            () ->
                gateway.<String>audited(
                    () -> {
                      throw broken;
                    },
                    steps::add,
                    failure -> steps.add(failure.outcome() + " " + failure.reason())))
        .isSameAs(broken);

    assertThat(steps).containsExactly("done", "FAILURE IllegalStateException");
  }
}
