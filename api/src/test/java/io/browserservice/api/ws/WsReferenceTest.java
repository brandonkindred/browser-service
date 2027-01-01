package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.looksee.browser.Browser;
import com.looksee.browser.MissingInputException;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.Action;
import com.looksee.browser.enums.BrowserType;
import com.looksee.browser.enums.MobileAction;
import io.appium.java_client.PerformsTouchActions;
import io.browserservice.api.dto.DomRemoveRequest;
import io.browserservice.api.dto.ElementActionRequest;
import io.browserservice.api.dto.ElementTouchRequest;
import io.browserservice.api.dto.MouseMoveRequest;
import io.browserservice.api.error.DesktopSessionRequiredException;
import io.browserservice.api.error.MobileSessionRequiredException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.service.ScreenshotRenderer;
import io.browserservice.api.service.SeleniumGuard;
import io.browserservice.api.service.SessionExecutor;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Interactive;

/**
 * Fails when {@code docs/websocket-api.md} no longer describes the WebSocket operations, and checks
 * the page's claims against the application's own request reading.
 *
 * <p>Run with {@code -Dwsdocs.update=true} to rewrite the committed page.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class WsReferenceTest {

  private static final String PAGE = "docs/websocket-api.md";
  private static final String UPDATE_PROPERTY = "wsdocs.update";
  private static final String UPDATE_COMMAND =
      "./mvnw -B test -pl api -am -Dtest=WsReferenceTest -Dsurefire.failIfNoSpecifiedTests=false -D"
          + UPDATE_PROPERTY
          + "=true";

  @Inject ObjectMapper mapper;
  @Inject RequestValidator validator;

  @Test
  void committedPageMatchesTheCatalog() throws IOException {
    String current = new WsReference(mapper).render(UPDATE_COMMAND);
    Path committed = resolveCommittedPath();

    if (Boolean.getBoolean(UPDATE_PROPERTY)) {
      Files.writeString(committed, current, StandardCharsets.UTF_8);
      return;
    }

    String howToUpdate =
        "Update it from the repository root and commit the result:\n  " + UPDATE_COMMAND;
    if (!Files.exists(committed)) {
      fail(PAGE + " is missing. " + howToUpdate);
    }
    List<String> expected = current.lines().toList();
    List<String> actual = Files.readString(committed, StandardCharsets.UTF_8).lines().toList();
    if (!actual.equals(expected)) {
      int line = 0;
      while (line < Math.min(actual.size(), expected.size())
          && actual.get(line).equals(expected.get(line))) {
        line++;
      }
      fail(
          PAGE
              + " is out of date. "
              + howToUpdate
              + "\nFirst difference at line "
              + (line + 1)
              + ":\n  committed: "
              + (line < actual.size() ? actual.get(line) : "<end of file>")
              + "\n  current:   "
              + (line < expected.size() ? expected.get(line) : "<end of file>"));
    }
  }

  @Test
  void everyListedFieldNameAndValueIsRead() throws Exception {
    WsReference reference = new WsReference(mapper);
    for (CommandDescriptor<?> d : WsReference.mockedCatalog().descriptors().values()) {
      List<WsReference.Property> properties = reference.properties(d.requestType());
      if (properties.isEmpty()) {
        continue;
      }
      ObjectNode all = mapper.createObjectNode();
      properties.forEach(p -> all.set(p.name(), mapper.valueToTree(sample(p))));
      all.put("not_a_field", true);

      Object request = validator.parse(all, d.requestType());
      for (RecordComponent component : d.requestType().getRecordComponents()) {
        assertThat(component.getAccessor().invoke(request))
            .as("%s %s", d.name(), component.getName())
            .isNotNull();
      }

      for (WsReference.Property p : properties) {
        ObjectNode without = all.deepCopy();
        without.remove(p.name());
        if (p.required()) {
          assertThatThrownBy(() -> validator.parse(without, d.requestType()))
              .as("%s without %s", d.name(), p.name())
              .isInstanceOf(ValidationFailedException.class);
        } else {
          validator.parse(without, d.requestType());
        }
        if (p.field().getType().isEnum()) {
          for (String value : WsReference.requestValues(p.field().getType())) {
            for (String spelling : List.of(value.toLowerCase(), value.toUpperCase())) {
              validator.parse(all.deepCopy().put(p.name(), spelling), d.requestType());
            }
          }
        }
      }
    }
  }

  @Test
  void engineEnumsAreNotReadByTheirConstantName() {
    assertThat(Action.DOUBLE_CLICK.name()).isEqualTo("DOUBLE_CLICK");
    ObjectNode params =
        mapper.createObjectNode().put("element_handle", "h").put("action", "DOUBLE_CLICK");

    assertThatThrownBy(() -> validator.parse(params, ElementActionRequest.class))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void invalidFieldsAreNamedAsThePageSays() {
    ObjectNode params = mapper.createObjectNode().put("action", "click");

    assertThatThrownBy(() -> validator.parse(params, ElementActionRequest.class))
        .isInstanceOfSatisfying(
            ValidationFailedException.class,
            e -> assertThat(e.getDetails().toString()).contains("elementHandle="));
    assertThatThrownBy(() -> validator.parse(mapper.createObjectNode(), AttachSessionRequest.class))
        .isInstanceOfSatisfying(
            ValidationFailedException.class,
            e -> assertThat(e.getDetails().toString()).contains("session_id="));
  }

  @Test
  void sendKeysNeedsInput() {
    Browser browser = mock(Browser.class, CALLS_REAL_METHODS);
    doReturn(mock(WebDriver.class, withSettings().extraInterfaces(Interactive.class)))
        .when(browser)
        .getDriver();
    MobileDevice device = mock(MobileDevice.class, CALLS_REAL_METHODS);
    doReturn(mock(WebDriver.class, withSettings().extraInterfaces(PerformsTouchActions.class)))
        .when(device)
        .getDriver();

    assertThatThrownBy(() -> browser.performAction(mock(WebElement.class), null, Action.SEND_KEYS))
        .isInstanceOf(MissingInputException.class);
    assertThatThrownBy(
            () -> device.performTouch(mock(WebElement.class), null, MobileAction.SEND_KEYS))
        .isInstanceOf(MissingInputException.class);
  }

  @Test
  void screenshotsAreBinaryEvenWhenBase64IsAsked() {
    CommandDispatcher dispatcher = new CommandDispatcher(validator, WsReference.mockedCatalog());
    WsConnectionState conn =
        new WsConnectionState(
            CallerId.of("tenant", "subject"),
            "c",
            "w",
            new SerialExecutor(Runnable::run),
            new Semaphore(1));
    conn.bind(UUID.randomUUID());

    for (String[] op :
        new String[][] {
          {"screenshot.page", "strategy", "VIEWPORT"},
          {"screenshot.element", "element_handle", "h"}
        }) {
      ObjectNode params = mapper.createObjectNode().put(op[1], op[2]).put("encoding", "BASE64");

      assertThat(dispatcher.dispatch(conn, op[0], params))
          .isInstanceOf(DispatchResult.Binary.class);
    }
  }

  @Test
  void sessionKindNotesMatchTheServices() {
    CallerId caller = CallerId.of("tenant", "subject");
    SessionStore store = new InMemorySessionStore();
    Duration ttl = Duration.ofMinutes(1);
    SessionHandle desktop =
        TestSessions.desktop(store, mock(Browser.class), caller, BrowserType.CHROME, ttl, ttl);
    SessionHandle mobile =
        TestSessions.mobile(store, mock(MobileDevice.class), caller, BrowserType.ANDROID, ttl, ttl);
    SessionRegistry registry = mock(SessionRegistry.class);
    when(registry.get(desktop.id())).thenReturn(desktop);
    when(registry.get(mobile.id())).thenReturn(mobile);
    SessionExecutor executor =
        new SessionExecutor(store, registry, mock(SessionLocks.class), mock(SeleniumGuard.class));
    BrowserOperationsService browser =
        new BrowserOperationsService(
            mock(SessionService.class),
            mock(NavigationPolicy.class),
            mock(ScreenshotRenderer.class),
            executor,
            store);
    ElementOperationsService elements =
        new ElementOperationsService(executor, mock(ScreenshotRenderer.class));

    assertThat(WsReference.SESSION_KIND.keySet())
        .containsExactlyInAnyOrder("element.action", "mouse.move", "dom.remove", "touch.tap");
    assertThatThrownBy(
            () ->
                elements.action(
                    mobile.id(), caller, new ElementActionRequest("h", Action.CLICK, null)))
        .isInstanceOf(DesktopSessionRequiredException.class);
    assertThatThrownBy(
            () -> browser.moveMouse(mobile.id(), caller, new MouseMoveRequest(null, null, null)))
        .isInstanceOf(DesktopSessionRequiredException.class);
    assertThatThrownBy(
            () -> browser.removeDom(mobile.id(), caller, new DomRemoveRequest(null, null)))
        .isInstanceOf(DesktopSessionRequiredException.class);
    assertThatThrownBy(
            () -> elements.touch(desktop.id(), caller, new ElementTouchRequest("h", null, null)))
        .isInstanceOf(MobileSessionRequiredException.class);
  }

  /** A value for the property that satisfies every operation that carries it. */
  private static Object sample(WsReference.Property property) {
    Class<?> type = property.field().getType();
    if (type.isEnum()) {
      return WsReference.requestValues(type).get(0);
    }
    if (type == UUID.class) {
      return UUID.randomUUID().toString();
    }
    if (type == Integer.class) {
      return 1;
    }
    if (type == Double.class) {
      return 0.5;
    }
    if (type == Boolean.class) {
      return true;
    }
    if (type == List.class) {
      return List.of("a");
    }
    return "x";
  }

  private static Path resolveCommittedPath() {
    Path cwd = Path.of("").toAbsolutePath();
    Path parent = cwd.getParent();
    Path name = cwd.getFileName();
    boolean inModule = parent != null && name != null && "api".equals(name.toString());
    return (inModule ? parent : cwd).resolve(PAGE);
  }
}
