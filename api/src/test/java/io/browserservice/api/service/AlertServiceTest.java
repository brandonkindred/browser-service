package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.AlertChoice;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.AlertRespondRequest;
import io.browserservice.api.dto.AlertStateResponse;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.openqa.selenium.Alert;
import org.openqa.selenium.NoAlertPresentException;
import org.openqa.selenium.NoSuchSessionException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.remote.UnreachableBrowserException;

class AlertServiceTest {

  private final SessionStore store = new InMemorySessionStore();

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");

  private SessionRegistry registry;
  private SessionLocks locks;
  private SeleniumGuard guard;
  private AlertService service;

  @BeforeEach
  void setUp() {
    EngineProperties props = props();
    registry = TestSessions.registry(props);
    locks = new SessionLocks(props, store);
    guard = Mockito.spy(new SeleniumGuard());
    service = new AlertService(new SessionExecutor(store, registry, locks, guard));
  }

  @Test
  void getAlertReturnsPresentTrueWithText() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    Alert alert = mock(Alert.class);
    when(driver.switchTo().alert()).thenReturn(alert);
    when(alert.getText()).thenReturn("are you sure?");
    UUID id = register(browser);

    AlertStateResponse resp = service.getAlert(id, ALICE);
    assertThat(resp.present()).isTrue();
    assertThat(resp.text()).isEqualTo("are you sure?");
  }

  @Test
  void getAlertReturnsAbsentWhenNoAlert() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.switchTo().alert()).thenThrow(new NoAlertPresentException("no"));
    UUID id = register(browser);

    AlertStateResponse resp = service.getAlert(id, ALICE);
    assertThat(resp.present()).isFalse();
    assertThat(resp.text()).isNull();
  }

  @Test
  void getAlertReturnsAbsentOnUnexpectedException() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.switchTo().alert()).thenThrow(new RuntimeException("other"));
    UUID id = register(browser);

    AlertStateResponse resp = service.getAlert(id, ALICE);
    assertThat(resp.present()).isFalse();
  }

  @Test
  void getAlertTextFailureStillReportsPresent() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    Alert alert = mock(Alert.class);
    when(driver.switchTo().alert()).thenReturn(alert);
    when(alert.getText()).thenThrow(new RuntimeException("x"));
    UUID id = register(browser);

    assertThat(service.getAlert(id, ALICE).text()).isNull();
  }

  @Test
  void respondAcceptsTheAlert() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    Alert alert = mock(Alert.class);
    when(driver.switchTo().alert()).thenReturn(alert);
    UUID id = register(browser);

    service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.ACCEPT, null));
    verify(alert).accept();
    verify(alert, never()).dismiss();
  }

  @Test
  void respondDismissesTheAlert() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    Alert alert = mock(Alert.class);
    when(driver.switchTo().alert()).thenReturn(alert);
    UUID id = register(browser);

    service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.DISMISS, null));
    verify(alert).dismiss();
  }

  @Test
  void respondSendsInputThenAccepts() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    Alert alert = mock(Alert.class);
    when(driver.switchTo().alert()).thenReturn(alert);
    UUID id = register(browser);

    service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.ACCEPT, "hello"));
    verify(alert).sendKeys("hello");
    verify(alert).accept();
  }

  @Test
  void respondSwallowsSendKeysFailure() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    Alert alert = mock(Alert.class);
    when(driver.switchTo().alert()).thenReturn(alert);
    org.mockito.Mockito.doThrow(new RuntimeException("sendKeys not supported"))
        .when(alert)
        .sendKeys("x");
    UUID id = register(browser);

    service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.ACCEPT, "x"));
    verify(alert).accept();
  }

  @Test
  void getAlertWithWrongOwnerThrowsSessionForbidden() {
    Browser browser = mock(Browser.class);
    UUID id = register(browser);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getAlert(id, BOB))
        .isInstanceOf(SessionForbiddenException.class);
  }

  @Test
  void respondWithWrongOwnerThrowsSessionForbidden() {
    Browser browser = mock(Browser.class);
    UUID id = register(browser);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.respond(id, BOB, new AlertRespondRequest(AlertChoice.ACCEPT, null)))
        .isInstanceOf(SessionForbiddenException.class);
  }

  @Test
  void respondIsNoOpWhenNoAlert() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.switchTo().alert()).thenThrow(new NoAlertPresentException("none"));
    UUID id = register(browser);

    service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.ACCEPT, null));
    // No throw; no verification target.
    assertThat(true).isTrue();
  }

  @Test
  void getAlertAndRespondRunUnderTheGuard() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class, Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    UUID id = register(browser);

    service.getAlert(id, ALICE);
    service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.ACCEPT, null));

    verify(guard, Mockito.times(2)).execute(Mockito.any());
  }

  @Test
  void restPathsPropagateTransportFailuresFromAlertLookup() {
    for (RuntimeException failure : transportFailures()) {
      Browser browser = mock(Browser.class);
      WebDriver driver = mock(WebDriver.class, Mockito.RETURNS_DEEP_STUBS);
      when(browser.getDriver()).thenReturn(driver);
      when(driver.switchTo().alert()).thenThrow(failure);
      UUID id = register(browser);

      assertThatThrownBy(() -> service.getAlert(id, ALICE)).isSameAs(failure);
      assertThatThrownBy(
              () -> service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.ACCEPT, null)))
          .isSameAs(failure);
    }
  }

  @Test
  void restPathsPropagateTransportFailuresFromAlertCalls() {
    for (RuntimeException failure : transportFailures()) {
      Browser browser = mock(Browser.class);
      WebDriver driver = mock(WebDriver.class, Mockito.RETURNS_DEEP_STUBS);
      when(browser.getDriver()).thenReturn(driver);
      Alert alert = mock(Alert.class);
      when(driver.switchTo().alert()).thenReturn(alert);
      when(alert.getText()).thenThrow(failure);
      Mockito.doThrow(failure).when(alert).sendKeys("x");
      UUID id = register(browser);

      assertThatThrownBy(() -> service.getAlert(id, ALICE)).isSameAs(failure);
      assertThatThrownBy(
              () -> service.respond(id, ALICE, new AlertRespondRequest(AlertChoice.ACCEPT, "x")))
          .isSameAs(failure);
      verify(alert, never()).accept();
    }
  }

  @Test
  void peekAlertSwallowsTransportFailures() {
    for (RuntimeException failure : transportFailures()) {
      Browser browser = mock(Browser.class);
      WebDriver driver = mock(WebDriver.class, Mockito.RETURNS_DEEP_STUBS);
      when(browser.getDriver()).thenReturn(driver);
      Alert alert = mock(Alert.class);
      when(driver.switchTo().alert()).thenReturn(alert).thenThrow(failure);
      when(alert.getText()).thenThrow(failure);
      SessionHandle handle = registry.get(register(browser));

      assertThat(AlertService.peekAlert(handle.binding()))
          .isEqualTo(new AlertStateResponse(true, null));
      assertThat(AlertService.peekAlert(handle.binding()))
          .isEqualTo(new AlertStateResponse(false, null));
    }
  }

  private static List<RuntimeException> transportFailures() {
    return List.of(
        new UnreachableBrowserException("gone"), new NoSuchSessionException("no session"));
  }

  private UUID register(Browser browser) {
    SessionHandle handle =
        TestSessions.desktop(
            store,
            browser,
            ALICE,
            BrowserType.CHROME,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    return handle.id();
  }

  private static EngineProperties props() {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, 5, 5000),
        new EngineProperties.SeleniumProps("", 0, 0, 0, false, 0),
        new EngineProperties.AppiumProps("", "", "", 0, 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
