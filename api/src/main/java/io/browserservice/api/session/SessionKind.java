package io.browserservice.api.session;

import java.util.Locale;

/** What opened a session. The names are stored in {@code browser_sessions}. */
public enum SessionKind {
  V1,
  WD_HUB,
  /** The short-lived session behind one capture. Only the database tells it apart from V1. */
  CAPTURE;

  /** The lower-case name used as a metric tag. */
  public String wireValue() {
    return name().toLowerCase(Locale.ROOT);
  }
}
