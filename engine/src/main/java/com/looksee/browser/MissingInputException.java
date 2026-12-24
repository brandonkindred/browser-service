package com.looksee.browser;

/**
 * An action needs input text and was given none. This is a mistake in the request, so callers can
 * tell it apart from other argument errors.
 */
public class MissingInputException extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception for the named action.
   *
   * @param action the action that needs input text
   */
  public MissingInputException(Object action) {
    super("input must not be null or empty for " + action);
  }
}
