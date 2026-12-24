package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;

class SessionHandleTest {

  private final UUID id = UUID.randomUUID();

  @Test
  void desktopFactoryBuildsDesktopBinding() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);

    SessionHandle handle = SessionHandle.desktop(id, browser);

    assertThat(handle.id()).isEqualTo(id);
    assertThat(handle.key()).isEqualTo(id.toString());
    assertThat(handle.binding().isMobile()).isFalse();
    assertThat(handle.binding().asBrowser()).isSameAs(browser);
    assertThat(handle.binding().ops()).isSameAs(browser);
    assertThat(handle.binding().driver()).isSameAs(driver);
    assertThat(handle.binding().lock()).isNotNull();
    assertThat(handle.binding().elements()).isNotNull();
    assertThat(handle.isClosed()).isFalse();
    assertThatThrownBy(handle.binding()::asMobileDevice).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void mobileFactoryBuildsMobileBinding() {
    MobileDevice device = mock(MobileDevice.class);
    WebDriver driver = mock(WebDriver.class);
    when(device.getDriver()).thenReturn(driver);

    SessionHandle handle = SessionHandle.mobile(id, device);

    assertThat(handle.binding().isMobile()).isTrue();
    assertThat(handle.binding().asMobileDevice()).isSameAs(device);
    assertThat(handle.binding().ops()).isSameAs(device);
    assertThat(handle.binding().driver()).isSameAs(driver);
    assertThatThrownBy(handle.binding()::asBrowser).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void closeOnceReturnsTrueFirstTimeAndFalseAfter() {
    Browser browser = mock(Browser.class);
    SessionHandle handle = SessionHandle.desktop(id, browser);

    assertThat(handle.closeOnce()).isTrue();
    assertThat(handle.closeOnce()).isFalse();
    assertThat(handle.isClosed()).isTrue();
    verify(browser).close();
  }

  @Test
  void concurrentClosesCloseTheDriverOnce() throws Exception {
    try (var pool = Executors.newFixedThreadPool(8)) {
      for (int round = 0; round < 50; round++) {
        Browser browser = mock(Browser.class);
        SessionHandle handle = SessionHandle.desktop(id, browser);
        List<Callable<Boolean>> closes = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
          closes.add(handle::closeOnce);
        }
        int winners = 0;
        for (var result : pool.invokeAll(closes)) {
          winners += result.get() ? 1 : 0;
        }
        assertThat(winners).isEqualTo(1);
        verify(browser, times(1)).close();
      }
    }
  }

  @Test
  void closeOnceSwallowsBrowserCloseException() {
    Browser browser = mock(Browser.class);
    doThrow(new RuntimeException("boom")).when(browser).close();

    assertThat(SessionHandle.desktop(id, browser).closeOnce()).isTrue();
  }

  @Test
  void closeOnceForMobileCallsMobileClose() {
    MobileDevice device = mock(MobileDevice.class);

    assertThat(SessionHandle.mobile(id, device).closeOnce()).isTrue();
    verify(device).close();
  }

  @Test
  void closeOnceForMobileSwallowsException() {
    MobileDevice device = mock(MobileDevice.class);
    doThrow(new RuntimeException("boom")).when(device).close();

    assertThat(SessionHandle.mobile(id, device).closeOnce()).isTrue();
  }
}
