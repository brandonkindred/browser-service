package io.browserservice.api.ws;

import static io.browserservice.api.ws.CommandDescriptor.bound;
import static io.browserservice.api.ws.CommandDescriptor.boundReadingParamsFirst;
import static io.browserservice.api.ws.CommandDescriptor.requireUnbound;
import static io.browserservice.api.ws.CommandDescriptor.unbound;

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
import io.browserservice.api.service.AlertService;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.ws.CommandDescriptor.NoParams;
import io.browserservice.api.ws.push.WatcherCoordinator;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every WebSocket operation, by name. A duplicate name stops the application from starting.
 *
 * <p>{@link CommandDispatcher} runs operations on a bound session from this catalog. Session
 * lifecycle and capture operations are still hand-written there too (#291); until they are not, one
 * of those has to be changed in both places.
 */
@Singleton
public final class CommandCatalog {

  private final Map<String, CommandDescriptor<?>> byName;

  /** Defines every operation over the services that carry it out. */
  public CommandCatalog(
      SessionService sessionService,
      BrowserOperationsService browserOps,
      ElementOperationsService elementOps,
      AlertService alertService,
      CaptureService captureService,
      WatcherCoordinator watchers) {
    this.byName =
        index(
            definitions(
                sessionService, browserOps, elementOps, alertService, captureService, watchers));
  }

  /** Builds the catalog when the application starts rather than on first use. */
  void onStart(@Observes StartupEvent event) {}

  /** The descriptors in definition order. */
  public Map<String, CommandDescriptor<?>> descriptors() {
    return Collections.unmodifiableMap(byName);
  }

  static Map<String, CommandDescriptor<?>> index(List<CommandDescriptor<?>> definitions) {
    Map<String, CommandDescriptor<?>> byName = new LinkedHashMap<>();
    for (CommandDescriptor<?> descriptor : definitions) {
      if (byName.put(descriptor.name(), descriptor) != null) {
        throw new IllegalStateException("duplicate command name: " + descriptor.name());
      }
    }
    return byName;
  }

  private static List<CommandDescriptor<?>> definitions(
      SessionService sessionService,
      BrowserOperationsService browserOps,
      ElementOperationsService elementOps,
      AlertService alertService,
      CaptureService captureService,
      WatcherCoordinator watchers) {
    return List.of(
        // Session lifecycle
        unbound(
            "session.create",
            CreateSessionRequest.class,
            (conn, req) -> {
              requireUnbound(conn);
              SessionResponse resp = sessionService.create(req, conn.caller());
              conn.bind(resp.sessionId());
              watchers.onSessionAttached(resp.sessionId(), conn);
              return resp;
            }),
        unbound(
            "session.attach",
            AttachSessionRequest.class,
            (conn, req) -> {
              requireUnbound(conn);
              // Bind only once describe() has confirmed the session is alive and the caller's.
              Object state = sessionService.describe(req.sessionId(), conn.caller());
              conn.bind(req.sessionId());
              watchers.onSessionAttached(req.sessionId(), conn);
              return state;
            }),
        bound(
            "session.describe",
            NoParams.class,
            (conn, id, caller, req) -> sessionService.describe(id, caller)),
        bound(
            "session.close",
            NoParams.class,
            (conn, id, caller, req) -> {
              sessionService.close(id, caller);
              watchers.onSessionDetached(id, conn);
              conn.unbind();
              return null;
            }),

        // Navigation
        bound(
            "navigation.navigate",
            NavigateRequest.class,
            (conn, id, caller, req) -> browserOps.navigate(id, caller, req)),
        bound(
            "navigation.source",
            NoParams.class,
            (conn, id, caller, req) -> browserOps.getSource(id, caller)),
        bound(
            "navigation.status",
            NoParams.class,
            (conn, id, caller, req) -> browserOps.getStatus(id, caller)),

        // Screenshots
        boundReadingParamsFirst(
            "screenshot.page",
            ScreenshotRequest.class,
            (conn, id, caller, req) ->
                png(browserOps.pageScreenshot(id, caller, req.strategy()).png())),
        boundReadingParamsFirst(
            "screenshot.element",
            ElementScreenshotRequest.class,
            (conn, id, caller, req) -> png(elementOps.elementScreenshot(id, caller, req).png())),

        // Capture (one-shot session under the hood; not bound to the WS connection)
        unbound(
            "capture.run",
            CaptureRequest.class,
            (conn, req) -> captureService.capture(req, conn.caller())),
        unbound(
            "capture.fetchScreenshot",
            FetchCaptureScreenshotRequest.class,
            (conn, req) ->
                png(captureService.fetchScreenshot(req.captureId(), conn.caller()).pngBytes())),

        // Alerts
        bound(
            "alert.state",
            NoParams.class,
            (conn, id, caller, req) -> alertService.getAlert(id, caller)),
        bound(
            "alert.respond",
            AlertRespondRequest.class,
            (conn, id, caller, req) -> {
              alertService.respond(id, caller, req);
              return null;
            }),

        // Script
        bound(
            "script.execute",
            ExecuteRequest.class,
            (conn, id, caller, req) -> browserOps.executeScript(id, caller, req)),

        // Mouse
        bound(
            "mouse.move",
            MouseMoveRequest.class,
            (conn, id, caller, req) -> {
              browserOps.moveMouse(id, caller, req);
              return null;
            }),

        // Elements
        bound(
            "element.find",
            FindElementRequest.class,
            (conn, id, caller, req) -> elementOps.find(id, caller, req)),
        bound(
            "element.action",
            ElementActionRequest.class,
            (conn, id, caller, req) -> {
              elementOps.action(id, caller, req);
              return null;
            }),

        // Touch
        bound(
            "touch.tap",
            ElementTouchRequest.class,
            (conn, id, caller, req) -> {
              elementOps.touch(id, caller, req);
              return null;
            }),

        // Scroll
        bound(
            "scroll.to",
            ScrollRequest.class,
            (conn, id, caller, req) -> browserOps.scroll(id, caller, req)),

        // Viewport
        bound(
            "viewport.state",
            NoParams.class,
            (conn, id, caller, req) -> browserOps.getViewport(id, caller)),

        // DOM
        bound(
            "dom.remove",
            DomRemoveRequest.class,
            (conn, id, caller, req) -> {
              browserOps.removeDom(id, caller, req);
              return null;
            }));
  }

  private static DispatchResult png(byte[] bytes) {
    return new DispatchResult.Binary("image/png", bytes);
  }
}
