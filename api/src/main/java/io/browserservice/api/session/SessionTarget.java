package io.browserservice.api.session;

import com.looksee.browser.enums.BrowserType;
import java.io.Serializable;
import java.util.Objects;

/** What a session drives: a browser this service started, or one a grid started for a client. */
public sealed interface SessionTarget extends Serializable {

  /** The browser's name, as stored in {@code browser_sessions}. */
  String browserName();

  /** The browser behind a {@code /v1} session or capture. */
  record Engine(BrowserType browserType) implements SessionTarget {

    /** Rejects a missing browser type. */
    public Engine {
      Objects.requireNonNull(browserType, "browserType");
    }

    @Override
    public String browserName() {
      return browserType.name();
    }
  }

  /**
   * The browser behind a {@code /wd/hub} session.
   *
   * @param sessionId the session ID on the grid
   * @param browserName the browser the grid reports, which need not be a {@link BrowserType}
   */
  record Grid(String sessionId, String browserName) implements SessionTarget {

    /** Rejects a missing session ID or browser name. */
    public Grid {
      Objects.requireNonNull(sessionId, "sessionId");
      Objects.requireNonNull(browserName, "browserName");
    }

    /** The key {@link SessionRegistry} files the session under; never a {@code /v1} key. */
    public String key() {
      return keyFor(sessionId);
    }

    /** The registry key of the session with this grid session ID. */
    public static String keyFor(String sessionId) {
      // Not a UUID, so it cannot take the place of a /v1 session in the registry.
      return "wd:" + sessionId;
    }
  }
}
