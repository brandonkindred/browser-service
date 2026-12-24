package com.looksee.browser.utils;

/** Utility class for inspecting HTML page source. */
public final class HtmlUtils {

  private HtmlUtils() {
    // Utility class — prevent instantiation
  }

  /**
   * Checks if the given source contains a 503 Service Temporarily Unavailable error.
   *
   * @param source the source to check
   * @return {@code true} if the source contains a 503 error, {@code false} otherwise
   *     <p>precondition: source != null
   */
  public static boolean is503Error(String source) {
    Args.notNull(source, "source");

    return source.contains("503 Service Temporarily Unavailable");
  }
}
