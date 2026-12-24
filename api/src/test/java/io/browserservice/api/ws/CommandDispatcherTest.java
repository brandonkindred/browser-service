package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import io.browserservice.api.error.SessionNotBoundException;
import io.browserservice.api.error.UnknownOpException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.service.AlertService;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.ws.push.WatcherCoordinator;
import jakarta.validation.Validation;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Operations on a bound session, dispatched from their descriptors. */
class CommandDispatcherTest {

  private final ObjectMapper mapper =
      new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
  private final BrowserOperationsService browserOps =
      mock(BrowserOperationsService.class, RETURNS_DEEP_STUBS);
  private final ElementOperationsService elementOps =
      mock(ElementOperationsService.class, RETURNS_DEEP_STUBS);
  private final AlertService alerts = mock(AlertService.class);
  private final SessionService sessions = mock(SessionService.class);
  private final CaptureService captures = mock(CaptureService.class);
  private final WatcherCoordinator watchers = mock(WatcherCoordinator.class);
  private final CommandDispatcher dispatcher =
      new CommandDispatcher(
          sessions,
          captures,
          watchers,
          new RequestValidator(Validation.buildDefaultValidatorFactory().getValidator(), mapper),
          new CommandCatalog(sessions, browserOps, elementOps, alerts, captures, watchers));

  private final CallerId caller = CallerId.of("tenant", "alice");
  private final UUID sessionId = UUID.randomUUID();

  static Stream<Arguments> operations() {
    return Stream.of(
        Arguments.of("navigation.navigate", "{\"url\":\"http://a.test\"}", "navigate"),
        Arguments.of("navigation.source", "null", "getSource"),
        Arguments.of("navigation.status", "null", "getStatus"),
        Arguments.of("screenshot.page", "{\"strategy\":\"VIEWPORT\"}", "pageScreenshot"),
        Arguments.of("screenshot.element", "{\"element_handle\":\"h\"}", "elementScreenshot"),
        Arguments.of("alert.state", "null", "getAlert"),
        Arguments.of("alert.respond", "{\"choice\":\"ACCEPT\"}", "respond"),
        Arguments.of("script.execute", "{\"script\":\"return 1\"}", "executeScript"),
        Arguments.of("mouse.move", "{\"mode\":\"OUT_OF_FRAME\"}", "moveMouse"),
        Arguments.of("element.find", "{\"xpath\":\"//a\"}", "find"),
        Arguments.of("element.action", "{\"element_handle\":\"h\",\"action\":\"CLICK\"}", "action"),
        Arguments.of("touch.tap", "{\"element_handle\":\"h\",\"action\":\"TAP\"}", "touch"),
        Arguments.of("scroll.to", "{\"mode\":\"TO_TOP\"}", "scroll"),
        Arguments.of("viewport.state", "null", "getViewport"),
        Arguments.of("dom.remove", "{\"preset\":\"GDPR\"}", "removeDom"));
  }

  @ParameterizedTest
  @MethodSource("operations")
  void callsTheServiceForTheBoundSession(String op, String params, String method) throws Exception {
    WsConnectionState conn = connection();
    conn.bind(sessionId);

    dispatcher.dispatch(conn, op, json(params));

    assertThat(
            Stream.of(browserOps, elementOps, alerts)
                .flatMap(s -> mockingDetails(s).getInvocations().stream()))
        .singleElement()
        .satisfies(
            call -> {
              assertThat(call.getMethod().getName()).isEqualTo(method);
              assertThat(call.getArguments()).startsWith(sessionId, caller);
            });
    assertThat(dispatcher.handWrittenOps()).doesNotContain(op);
  }

  @ParameterizedTest
  @MethodSource("operations")
  void refusesAnUnboundConnection(String op, String params, String method) {
    assertThatThrownBy(() -> dispatcher.dispatch(connection(), op, json(params)))
        .isInstanceOf(SessionNotBoundException.class);
    verifyNoInteractions(browserOps, elementOps, alerts);
  }

  @Test
  void reportsTheMissingSessionBeforeInvalidParams() {
    for (String op :
        List.of(
            "navigation.navigate",
            "alert.respond",
            "script.execute",
            "mouse.move",
            "element.find",
            "element.action",
            "touch.tap",
            "scroll.to",
            "dom.remove")) {
      assertThatThrownBy(() -> dispatcher.dispatch(connection(), op, null))
          .as(op)
          .isInstanceOf(SessionNotBoundException.class);
    }
  }

  @Test
  void screenshotsReportInvalidParamsBeforeTheMissingSession() {
    for (String op : List.of("screenshot.page", "screenshot.element")) {
      assertThatThrownBy(() -> dispatcher.dispatch(connection(), op, null))
          .as(op)
          .isInstanceOf(ValidationFailedException.class);
    }
  }

  @Test
  void operationsWithoutParamsIgnoreWhatTheFrameCarries() throws Exception {
    WsConnectionState conn = connection();
    conn.bind(sessionId);

    for (String op :
        List.of("navigation.source", "navigation.status", "alert.state", "viewport.state")) {
      dispatcher.dispatch(conn, op, json("\"unexpected\""));
      dispatcher.dispatch(conn, op, json("{\"unexpected\":1}"));
    }
  }

  @Test
  void screenshotsAreBinaryPngResults() throws Exception {
    byte[] page = {1, 2};
    byte[] element = {3};
    when(browserOps.pageScreenshot(any(), any(), any()).png()).thenReturn(page);
    when(elementOps.elementScreenshot(any(), any(), any()).png()).thenReturn(element);
    WsConnectionState conn = connection();
    conn.bind(sessionId);

    assertThat(dispatcher.dispatch(conn, "screenshot.page", json("{\"strategy\":\"VIEWPORT\"}")))
        .isEqualTo(new DispatchResult.Binary("image/png", page));
    assertThat(dispatcher.dispatch(conn, "screenshot.element", json("{\"element_handle\":\"h\"}")))
        .isEqualTo(new DispatchResult.Binary("image/png", element));
  }

  @Test
  void unknownOperationsAreRejected() {
    assertThatThrownBy(() -> dispatcher.dispatch(connection(), "does.not.exist", null))
        .isInstanceOf(UnknownOpException.class);
  }

  private JsonNode json(String text) throws JsonProcessingException {
    return mapper.readTree(text);
  }

  private WsConnectionState connection() {
    return new WsConnectionState(
        caller, "c", "w", new SerialExecutor(Runnable::run), new Semaphore(1));
  }
}
