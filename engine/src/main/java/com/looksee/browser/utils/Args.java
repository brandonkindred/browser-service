package com.looksee.browser.utils;

/**
 * Argument checks that run in every environment, unlike {@code assert}, which the JVM skips unless
 * started with {@code -ea}.
 */
public final class Args {

  private Args() {
    // Utility class — prevent instantiation
  }

  /**
   * Returns {@code value} if it is not null.
   *
   * @param value the argument to check
   * @param name the argument name, used in the error message
   * @param <T> the argument type
   * @return the value
   * @throws IllegalArgumentException if the value is null
   */
  public static <T> T notNull(T value, String name) {
    if (value == null) {
      throw new IllegalArgumentException(name + " must not be null");
    }
    return value;
  }

  /**
   * Returns {@code value} if it is neither null nor empty.
   *
   * @param value the argument to check
   * @param name the argument name, used in the error message
   * @return the value
   * @throws IllegalArgumentException if the value is null or empty
   */
  public static String notEmpty(String value, String name) {
    if (value == null || value.isEmpty()) {
      throw new IllegalArgumentException(name + " must not be null or empty");
    }
    return value;
  }
}
