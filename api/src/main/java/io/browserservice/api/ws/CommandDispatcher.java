package io.browserservice.api.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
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
import io.browserservice.api.dto.ScrollRequest;
import io.browserservice.api.dto.SessionResponse;
import io.browserservice.api.error.UnknownOpException;
import io.browserservice.api.service.AlertService;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.ws.push.WatcherCoordinator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Maps WS command frames to existing service calls. No business logic here — every entry reads
 * params through the {@link RequestValidator} it shares with REST, and delegates to a service whose
 * contract is already exercised by the REST controllers.
 */
@Component
public class CommandDispatcher {

  private final SessionService sessionService;
  private final BrowserOperationsService browserOps;
  private final ElementOperationsService elementOps;
  private final AlertService alertService;
  private final CaptureService captureService;
  private final WatcherCoordinator watchers;
  private final RequestValidator requestValidator;

  private final Map<String, CommandHandler> handlers;

  public CommandDispatcher(
      SessionService sessionService,
      BrowserOperationsService browserOps,
      ElementOperationsService elementOps,
      AlertService alertService,
      CaptureService captureService,
      WatcherCoordinator watchers,
      RequestValidator requestValidator) {
    this.sessionService = sessionService;
    this.browserOps = browserOps;
    this.elementOps = elementOps;
    this.alertService = alertService;
    this.captureService = captureService;
    this.watchers = watchers;
    this.requestValidator = requestValidator;
    this.handlers = buildHandlers();
  }

  public DispatchResult dispatch(WsConnectionState conn, String op, JsonNode params) {
    CommandHandler handler = handlers.get(op);
    if (handler == null) {
      throw new UnknownOpException(op);
    }
    Object result = handler.handle(conn, params == null ? NullNode.getInstance() : params);
    return result instanceof DispatchResult dr ? dr : new DispatchResult.Json(result);
  }

  private Map<String, CommandHandler> buildHandlers() {
    Map<String, CommandHandler> h = new HashMap<>();

    // Session lifecycle
    h.put(
        "session.create",
        (conn, params) -> {
          CommandDescriptor.requireUnbound(conn);
          CreateSessionRequest req = requestValidator.parse(params, CreateSessionRequest.class);
          SessionResponse resp = sessionService.create(req, conn.caller());
          conn.bind(resp.sessionId());
          watchers.onSessionAttached(resp.sessionId(), conn);
          return resp;
        });
    h.put(
        "session.attach",
        (conn, params) -> {
          CommandDescriptor.requireUnbound(conn);
          UUID sessionId = requestValidator.parse(params, AttachSessionRequest.class).sessionId();
          // Resolve state first; only bind once we've confirmed the session is still alive
          // and the caller owns it. describe() delegates to requireOwner, so a wrong-owner
          // attempt throws SessionForbiddenException, which the WS handler closes with 4403.
          // Otherwise a SessionNotFoundException would leave the connection bound to a dead
          // id and fail every subsequent session.create / session.attach with already_bound.
          Object state = sessionService.describe(sessionId, conn.caller());
          conn.bind(sessionId);
          watchers.onSessionAttached(sessionId, conn);
          return state;
        });
    h.put(
        "session.describe",
        (conn, params) ->
            sessionService.describe(CommandDescriptor.requireBound(conn), conn.caller()));
    h.put(
        "session.close",
        (conn, params) -> {
          UUID id = CommandDescriptor.requireBound(conn);
          sessionService.close(id, conn.caller());
          watchers.onSessionDetached(id, conn);
          conn.unbind();
          return null;
        });

    // Navigation
    h.put(
        "navigation.navigate",
        (conn, params) ->
            browserOps.navigate(
                CommandDescriptor.requireBound(conn),
                conn.caller(),
                requestValidator.parse(params, NavigateRequest.class)));
    h.put(
        "navigation.source",
        (conn, params) ->
            browserOps.getSource(CommandDescriptor.requireBound(conn), conn.caller()));
    h.put(
        "navigation.status",
        (conn, params) ->
            browserOps.getStatus(CommandDescriptor.requireBound(conn), conn.caller()));

    // Screenshots — WS-C: emit a (binary-header, binary-frame) pair instead of base64.
    h.put(
        "screenshot.page",
        (conn, params) -> {
          ScreenshotRequest req = requestValidator.parse(params, ScreenshotRequest.class);
          return new DispatchResult.Binary(
              "image/png",
              browserOps
                  .pageScreenshot(
                      CommandDescriptor.requireBound(conn), conn.caller(), req.strategy())
                  .png());
        });
    h.put(
        "screenshot.element",
        (conn, params) -> {
          ElementScreenshotRequest req =
              requestValidator.parse(params, ElementScreenshotRequest.class);
          return new DispatchResult.Binary(
              "image/png",
              elementOps
                  .elementScreenshot(CommandDescriptor.requireBound(conn), conn.caller(), req)
                  .png());
        });

    // Capture (one-shot session under the hood; not bound to the WS connection)
    h.put(
        "capture.run",
        (conn, params) ->
            captureService.capture(
                requestValidator.parse(params, CaptureRequest.class), conn.caller()));
    h.put(
        "capture.fetchScreenshot",
        (conn, params) -> {
          UUID captureId =
              requestValidator.parse(params, FetchCaptureScreenshotRequest.class).captureId();
          byte[] png = captureService.fetchScreenshot(captureId, conn.caller()).pngBytes();
          return new DispatchResult.Binary("image/png", png);
        });

    // Alerts
    h.put(
        "alert.state",
        (conn, params) ->
            alertService.getAlert(CommandDescriptor.requireBound(conn), conn.caller()));
    h.put(
        "alert.respond",
        (conn, params) -> {
          alertService.respond(
              CommandDescriptor.requireBound(conn),
              conn.caller(),
              requestValidator.parse(params, AlertRespondRequest.class));
          return null;
        });

    // Script
    h.put(
        "script.execute",
        (conn, params) ->
            browserOps.executeScript(
                CommandDescriptor.requireBound(conn),
                conn.caller(),
                requestValidator.parse(params, ExecuteRequest.class)));

    // Mouse
    h.put(
        "mouse.move",
        (conn, params) -> {
          browserOps.moveMouse(
              CommandDescriptor.requireBound(conn),
              conn.caller(),
              requestValidator.parse(params, MouseMoveRequest.class));
          return null;
        });

    // Elements
    h.put(
        "element.find",
        (conn, params) ->
            elementOps.find(
                CommandDescriptor.requireBound(conn),
                conn.caller(),
                requestValidator.parse(params, FindElementRequest.class)));
    h.put(
        "element.action",
        (conn, params) -> {
          elementOps.action(
              CommandDescriptor.requireBound(conn),
              conn.caller(),
              requestValidator.parse(params, ElementActionRequest.class));
          return null;
        });

    // Touch
    h.put(
        "touch.tap",
        (conn, params) -> {
          elementOps.touch(
              CommandDescriptor.requireBound(conn),
              conn.caller(),
              requestValidator.parse(params, ElementTouchRequest.class));
          return null;
        });

    // Scroll
    h.put(
        "scroll.to",
        (conn, params) ->
            browserOps.scroll(
                CommandDescriptor.requireBound(conn),
                conn.caller(),
                requestValidator.parse(params, ScrollRequest.class)));

    // Viewport
    h.put(
        "viewport.state",
        (conn, params) ->
            browserOps.getViewport(CommandDescriptor.requireBound(conn), conn.caller()));

    // DOM
    h.put(
        "dom.remove",
        (conn, params) -> {
          browserOps.removeDom(
              CommandDescriptor.requireBound(conn),
              conn.caller(),
              requestValidator.parse(params, DomRemoveRequest.class));
          return null;
        });

    return Map.copyOf(h);
  }

  public Set<String> ops() {
    return handlers.keySet();
  }

  @FunctionalInterface
  interface CommandHandler {
    Object handle(WsConnectionState conn, JsonNode params);
  }
}
