package com.looksee.browser.utils;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

public class HtmlUtilsTest {

  @Test
  public void testIs503ErrorTrue() {
    assertTrue(HtmlUtils.is503Error("503 Service Temporarily Unavailable"));
  }

  @Test
  public void testIs503ErrorFalse() {
    assertFalse(HtmlUtils.is503Error("<html>200 OK</html>"));
  }

  @Test
  public void testIs503ErrorEmptyString() {
    assertFalse(HtmlUtils.is503Error(""));
  }

  @Test
  public void testIs503ErrorPartialMatch() {
    assertFalse(HtmlUtils.is503Error("503 error"));
    assertTrue(HtmlUtils.is503Error("Error: 503 Service Temporarily Unavailable, please retry"));
  }

  @Test
  public void testIs503ErrorWithHtmlWrapper() {
    assertTrue(
        HtmlUtils.is503Error(
            "<html><body><h1>503 Service Temporarily Unavailable</h1></body></html>"));
  }
}
