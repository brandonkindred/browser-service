package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.DesktopDriver;
import com.looksee.browser.DriverOps;
import com.looksee.browser.TouchDriver;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.error.MobileSessionRequiredException;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The order and cost of the checks that run before a command takes the session lock. */
class SessionExecutorSupportTest {

  private static final CallerId ALICE = CallerId.of("tenant", "alice");
  private static final CallerId BOB = CallerId.of("tenant", "bob");

  private final SessionStore store = spy(new InMemorySessionStore());
  private final SessionRegistry registry = mock(SessionRegistry.class);
  private final SessionLocks locks = mock(SessionLocks.class);
  private final SessionExecutor executor =
      new SessionExecutor(store, registry, locks, mock(SeleniumGuard.class));
  private final SessionHandle desktop =
      TestSessions.desktop(
          store,
          mock(Browser.class),
          ALICE,
          BrowserType.CHROME,
          Duration.ofMinutes(1),
          Duration.ofMinutes(1));

  @Test
  void unsupportedCommandFailsBeforeTheLockWithOneOwnerLookup() {
    when(registry.get(desktop.id())).thenReturn(desktop);

    assertThatThrownBy(() -> run(ALICE, TouchDriver.class))
        .isInstanceOf(MobileSessionRequiredException.class);

    verify(store, times(1)).lookup(desktop.id());
    verifyNoInteractions(locks);
  }

  @Test
  void anotherCallerLearnsNothingAboutTheSessionKind() {
    assertThatThrownBy(() -> run(BOB, TouchDriver.class))
        .isInstanceOf(SessionForbiddenException.class);
    assertThatThrownBy(() -> run(BOB, DesktopDriver.class))
        .isInstanceOf(SessionForbiddenException.class);

    verifyNoInteractions(registry, locks);
  }

  private void run(CallerId caller, Class<? extends DriverOps> needs) {
    executor.runVoid(
        desktop.id(),
        caller,
        SessionExecutor.Policy.INTERACTIVE,
        needs,
        () -> {},
        (handle, driver) -> {});
  }
}
