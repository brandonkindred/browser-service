package io.browserservice.api.session;

import java.util.Locale;

/** Which surface opened a session. The names are stored in {@code browser_sessions}. */
public enum SessionKind {
  V1,
  WD_HUB;

  /** The lower-case name used as a metric tag. */
  public String wireValue() {
    return name().toLowerCase(Locale.ROOT);
  }
}
