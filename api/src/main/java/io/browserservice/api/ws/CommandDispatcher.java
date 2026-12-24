package io.browserservice.api.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CreateSessionRequest;
import io.browserservice.api.dto.SessionResponse;
import io.browserservice.api.error.UnknownOpException;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.ws.CommandDescriptor.NoParams;
import io.browserservice.api.ws.push.WatcherCoordinator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Runs WS command frames. Operations on a bound session are run from their {@link
 * CommandDescriptor}; session lifecycle and capture operations still have hand-written entries here
 * (#291). Params are read through the {@link RequestValidator} shared with REST.
 */
@Component
public class CommandDispatcher {

  private final SessionService sessionService;
  private final CaptureService captureService;
  private final WatcherCoordinator watchers;
  private final RequestValidator requestValidator;
  private final CommandCatalog catalog;

  private final Map<String, CommandHandler> handlers;

  public CommandDispatcher(
      SessionService sessionService,
      CaptureService captureService,
      WatcherCoordinator watchers,
      RequestValidator requestValidator,
      CommandCatalog catalog) {
    this.sessionService = sessionService;
    this.captureService = captureService;
    this.watchers = watchers;
    this.requestValidator = requestValidator;
    this.catalog = catalog;
    this.handlers = buildHandlers();
  }

  public DispatchResult dispatch(WsConnectionState conn, String op, JsonNode params) {
    JsonNode input = params == null ? NullNode.getInstance() : params;
    CommandHandler handler = handlers.get(op);
    Object result =
        handler != null ? handler.handle(conn, input) : run(descriptor(op), conn, input);
    return result instanceof DispatchResult dr ? dr : new DispatchResult.Json(result);
  }

  private CommandDescriptor<?> descriptor(String op) {
    CommandDescriptor<?> descriptor = catalog.descriptors().get(op);
    if (descriptor == null) {
      throw new UnknownOpException(op);
    }
    return descriptor;
  }

  private <R> Object run(CommandDescriptor<R> descriptor, WsConnectionState conn, JsonNode params) {
    if (descriptor.needsSession() && !descriptor.paramsFirst()) {
      CommandDescriptor.requireBound(conn);
    }
    // Operations without params ignore whatever the frame carries.
    R request =
        descriptor.requestType() == NoParams.class
            ? descriptor.requestType().cast(new NoParams())
            : requestValidator.parse(params, descriptor.requestType());
    return descriptor.handler().handle(conn, request);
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

    return Map.copyOf(h);
  }

  Set<String> handWrittenOps() {
    return handlers.keySet();
  }

  @FunctionalInterface
  interface CommandHandler {
    Object handle(WsConnectionState conn, JsonNode params);
  }
}
