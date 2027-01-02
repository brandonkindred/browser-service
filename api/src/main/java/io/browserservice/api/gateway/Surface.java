package io.browserservice.api.gateway;

import java.util.Optional;

/** The ways a command can arrive. */
public enum Surface {
  REST,
  WEB_SOCKET,
  /** {@code /wd/hub}. */
  WEB_DRIVER;

  /**
   * The HTTP surface that serves {@code path}; empty for health, docs and other paths. WebSocket
   * commands arrive over an open connection, so no path leads to {@link #WEB_SOCKET}.
   */
  public static Optional<Surface> of(String path) {
    if (path == null) {
      return Optional.empty();
    }
    String normalized = path.startsWith("/") ? path.substring(1) : path;
    if (isUnder(normalized, "v1")) {
      return Optional.of(REST);
    }
    return isUnder(normalized, "wd/hub") ? Optional.of(WEB_DRIVER) : Optional.empty();
  }

  private static boolean isUnder(String path, String root) {
    return path.equals(root) || path.startsWith(root + "/");
  }
}
