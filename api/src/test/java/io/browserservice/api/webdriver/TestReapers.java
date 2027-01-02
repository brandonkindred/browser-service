package io.browserservice.api.webdriver;

import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionReaper;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** A {@link SessionReaper} that closes proxy sessions through the service under test. */
final class TestReapers {

  private TestReapers() {}

  static SessionReaper reaper(
      SessionStore store, SessionRegistry registry, WebDriverProxyService service) {
    return new SessionReaper(
        new SessionLifecycle(store, registry, TestSessions.noEvents()),
        store,
        registry,
        new SimpleMeterRegistry(),
        service);
  }
}
