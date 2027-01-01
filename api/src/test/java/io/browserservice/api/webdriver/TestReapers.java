package io.browserservice.api.webdriver;

import static org.mockito.Mockito.mock;

import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionReaper;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** A {@link SessionReaper} that closes proxy sessions through the service under test. */
final class TestReapers {

  private TestReapers() {}

  static SessionReaper reaper(SessionRegistry registry, WebDriverProxyService service) {
    SessionStore store = new InMemorySessionStore();
    return new SessionReaper(
        new SessionLifecycle(store, registry, TestSessions.noEvents()),
        store,
        registry,
        mock(BrowserSessionTracker.class),
        new SimpleMeterRegistry(),
        service);
  }
}
