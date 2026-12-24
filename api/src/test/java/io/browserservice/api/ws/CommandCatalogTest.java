package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.browserservice.api.dto.AlertRespondRequest;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CreateSessionRequest;
import io.browserservice.api.dto.DomRemoveRequest;
import io.browserservice.api.dto.ElementActionRequest;
import io.browserservice.api.dto.ElementScreenshotRequest;
import io.browserservice.api.dto.ElementTouchRequest;
import io.browserservice.api.dto.ExecuteRequest;
import io.browserservice.api.dto.FindElementRequest;
import io.browserservice.api.dto.MouseMoveRequest;
import io.browserservice.api.dto.NavigateRequest;
import io.browserservice.api.dto.ScreenshotRequest;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.dto.ScrollRequest;
import io.browserservice.api.dto.SessionResponse;
import io.browserservice.api.error.AlreadyBoundException;
import io.browserservice.api.error.SessionNotBoundException;
import io.browserservice.api.service.AlertService;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.ws.CommandDescriptor.NoParams;
import io.browserservice.api.ws.push.WatcherCoordinator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.mockito.Mockito;

class CommandCatalogTest {

  private final SessionService sessions = mock(SessionService.class);
  private final BrowserOperationsService browserOps =
      mock(BrowserOperationsService.class, Mockito.RETURNS_DEEP_STUBS);
  private final ElementOperationsService elementOps =
      mock(ElementOperationsService.class, Mockito.RETURNS_DEEP_STUBS);
  private final AlertService alerts = mock(AlertService.class);
  private final CaptureService captures = mock(CaptureService.class, Mockito.RETURNS_DEEP_STUBS);
  private final WatcherCoordinator watchers = mock(WatcherCoordinator.class);

  private final CommandCatalog catalog =
      new CommandCatalog(sessions, browserOps, elementOps, alerts, captures, watchers);

  private final CallerId caller = CallerId.of("tenant", "alice");
  private final UUID sessionId = UUID.randomUUID();

  static Stream<Arguments> operations() {
    return Stream.of(
        Arguments.of("session.create", CreateSessionRequest.class, false),
        Arguments.of("session.attach", AttachSessionRequest.class, false),
        Arguments.of("session.describe", NoParams.class, true),
        Arguments.of("session.close", NoParams.class, true),
        Arguments.of("navigation.navigate", NavigateRequest.class, true),
        Arguments.of("navigation.source", NoParams.class, true),
        Arguments.of("navigation.status", NoParams.class, true),
        Arguments.of("screenshot.page", ScreenshotRequest.class, true),
        Arguments.of("screenshot.element", ElementScreenshotRequest.class, true),
        Arguments.of("capture.run", CaptureRequest.class, false),
        Arguments.of("capture.fetchScreenshot", FetchCaptureScreenshotRequest.class, false),
        Arguments.of("alert.state", NoParams.class, true),
        Arguments.of("alert.respond", AlertRespondRequest.class, true),
        Arguments.of("script.execute", ExecuteRequest.class, true),
        Arguments.of("mouse.move", MouseMoveRequest.class, true),
        Arguments.of("element.find", FindElementRequest.class, true),
        Arguments.of("element.action", ElementActionRequest.class, true),
        Arguments.of("touch.tap", ElementTouchRequest.class, true),
        Arguments.of("scroll.to", ScrollRequest.class, true),
        Arguments.of("viewport.state", NoParams.class, true),
        Arguments.of("dom.remove", DomRemoveRequest.class, true));
  }

  @ParameterizedTest
  @MethodSource("operations")
  void describesEachOperation(String name, Class<?> requestType, boolean needsSession) {
    CommandDescriptor<?> descriptor = catalog.descriptors().get(name);

    assertThat(descriptor.name()).isEqualTo(name);
    assertThat(descriptor.requestType()).isEqualTo(requestType);
    assertThat(descriptor.needsSession()).isEqualTo(needsSession);
    assertThat(descriptor.handler()).isNotNull();
  }

  @Test
  void definesExactlyTheListedOperations() {
    assertThat(catalog.descriptors().keySet())
        .hasSize(21)
        .containsExactlyInAnyOrderElementsOf(operations().map(a -> (String) a.get()[0]).toList());
  }

  /** Guards the two definitions of session and capture operations until #291. */
  @Test
  void onlySessionAndCaptureOperationsAreStillHandWritten() {
    CommandDispatcher dispatcher =
        new CommandDispatcher(sessions, captures, watchers, mock(RequestValidator.class), catalog);

    assertThat(dispatcher.handWrittenOps())
        .containsExactlyInAnyOrder(
            "session.create",
            "session.attach",
            "session.describe",
            "session.close",
            "capture.run",
            "capture.fetchScreenshot");
    assertThat(catalog.descriptors().keySet()).containsAll(dispatcher.handWrittenOps());
  }

  @Test
  void duplicateNamesAreRejected() {
    CommandDescriptor<NoParams> first =
        CommandDescriptor.unbound("a.b", NoParams.class, (conn, req) -> null);
    CommandDescriptor<NoParams> second =
        CommandDescriptor.bound("a.b", NoParams.class, (conn, id, who, req) -> null);

    assertThatThrownBy(() -> CommandCatalog.index(List.of(first, second)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("duplicate command name: a.b");
  }

  @Test
  void boundOperationsRefuseAnUnboundConnection() {
    WsConnectionState conn = connection();

    catalog.descriptors().values().stream()
        .filter(CommandDescriptor::needsSession)
        .forEach(
            d ->
                assertThatThrownBy(() -> d.handler().handle(conn, null))
                    .as(d.name())
                    .isInstanceOf(SessionNotBoundException.class));
  }

  @Test
  void createAndAttachBindOnlyUnboundConnections() {
    CreateSessionRequest create = new CreateSessionRequest(null, null);
    SessionResponse created = mock(SessionResponse.class);
    when(created.sessionId()).thenReturn(sessionId);
    when(sessions.create(create, caller)).thenReturn(created);
    WsConnectionState conn = connection();

    assertThat(run("session.create", conn, create)).isSameAs(created);
    assertThat(conn.boundSessionId()).isEqualTo(sessionId);
    verify(watchers).onSessionAttached(sessionId, conn);
    assertThatThrownBy(() -> run("session.create", conn, create))
        .isInstanceOf(AlreadyBoundException.class);
    assertThatThrownBy(
            () -> run("session.attach", conn, new AttachSessionRequest(UUID.randomUUID())))
        .isInstanceOf(AlreadyBoundException.class);

    WsConnectionState other = connection();
    run("session.attach", other, new AttachSessionRequest(sessionId));
    InOrder order = inOrder(sessions, watchers);
    order.verify(sessions).describe(sessionId, caller);
    order.verify(watchers).onSessionAttached(sessionId, other);
    assertThat(other.boundSessionId()).isEqualTo(sessionId);
  }

  @Test
  void handlersCallTheirService() {
    WsConnectionState conn = connection();
    conn.bind(sessionId);
    NoParams none = new NoParams();

    run("session.describe", conn, none);
    verify(sessions).describe(sessionId, caller);

    NavigateRequest navigate = new NavigateRequest("u", null);
    run("navigation.navigate", conn, navigate);
    verify(browserOps).navigate(sessionId, caller, navigate);
    run("navigation.source", conn, none);
    verify(browserOps).getSource(sessionId, caller);
    run("navigation.status", conn, none);
    verify(browserOps).getStatus(sessionId, caller);

    assertThat(
            run("screenshot.page", conn, new ScreenshotRequest(ScreenshotStrategy.VIEWPORT, null)))
        .isInstanceOf(DispatchResult.Binary.class);
    verify(browserOps).pageScreenshot(sessionId, caller, ScreenshotStrategy.VIEWPORT);
    ElementScreenshotRequest elementShot = new ElementScreenshotRequest("h", null);
    assertThat(run("screenshot.element", conn, elementShot))
        .isInstanceOf(DispatchResult.Binary.class);
    verify(elementOps).elementScreenshot(sessionId, caller, elementShot);

    CaptureRequest capture = new CaptureRequest("u", null, null, null, null, null);
    run("capture.run", conn, capture);
    verify(captures).capture(capture, caller);
    UUID captureId = UUID.randomUUID();
    when(captures.fetchScreenshot(any(), any()).pngBytes()).thenReturn(new byte[] {1});
    assertThat(run("capture.fetchScreenshot", conn, new FetchCaptureScreenshotRequest(captureId)))
        .isInstanceOf(DispatchResult.Binary.class);
    verify(captures).fetchScreenshot(captureId, caller);

    run("alert.state", conn, none);
    verify(alerts).getAlert(sessionId, caller);
    AlertRespondRequest respond = new AlertRespondRequest(null, null);
    run("alert.respond", conn, respond);
    verify(alerts).respond(sessionId, caller, respond);

    ExecuteRequest execute = new ExecuteRequest("s", null);
    run("script.execute", conn, execute);
    verify(browserOps).executeScript(sessionId, caller, execute);
    MouseMoveRequest mouse = new MouseMoveRequest(null, null, null);
    run("mouse.move", conn, mouse);
    verify(browserOps).moveMouse(sessionId, caller, mouse);
    FindElementRequest find = new FindElementRequest("//a");
    run("element.find", conn, find);
    verify(elementOps).find(sessionId, caller, find);
    ElementActionRequest action = new ElementActionRequest("h", null, null);
    run("element.action", conn, action);
    verify(elementOps).action(sessionId, caller, action);
    ElementTouchRequest touch = new ElementTouchRequest("h", null, null);
    run("touch.tap", conn, touch);
    verify(elementOps).touch(sessionId, caller, touch);
    ScrollRequest scroll = new ScrollRequest(null, null, null);
    run("scroll.to", conn, scroll);
    verify(browserOps).scroll(sessionId, caller, scroll);
    run("viewport.state", conn, none);
    verify(browserOps).getViewport(sessionId, caller);
    DomRemoveRequest remove = new DomRemoveRequest(null, null);
    run("dom.remove", conn, remove);
    verify(browserOps).removeDom(sessionId, caller, remove);

    run("session.close", conn, none);
    verify(sessions).close(sessionId, caller);
    verify(watchers).onSessionDetached(sessionId, conn);
    assertThat(conn.boundSessionId()).isNull();
  }

  @SuppressWarnings("unchecked")
  private <R> Object run(String name, WsConnectionState conn, R request) {
    return ((CommandDescriptor<R>) catalog.descriptors().get(name)).handler().handle(conn, request);
  }

  private WsConnectionState connection() {
    return new WsConnectionState(
        caller, "c", "w", new SerialExecutor(Runnable::run), new Semaphore(1));
  }
}
