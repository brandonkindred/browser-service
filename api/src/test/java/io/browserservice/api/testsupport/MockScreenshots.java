package io.browserservice.api.testsupport;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;

/**
 * Lets a mock driver dispatch screenshots as a real one does, so that tests stub the capture that
 * the driver ends up calling.
 */
public final class MockScreenshots {

  private MockScreenshots() {}

  /** Makes {@code browser} dispatch screenshots. */
  public static void dispatch(Browser browser) {
    doCallRealMethod().when(browser).pageScreenshot(any());
    doCallRealMethod().when(browser).elementScreenshot(any());
  }

  /** Makes {@code device} dispatch screenshots. */
  public static void dispatch(MobileDevice device) {
    doCallRealMethod().when(device).pageScreenshot(any());
    doCallRealMethod().when(device).elementScreenshot(any());
  }
}
