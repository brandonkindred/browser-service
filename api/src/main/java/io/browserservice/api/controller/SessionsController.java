package io.browserservice.api.controller;

import io.browserservice.api.dto.CreateSessionRequest;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.dto.SessionListResponse;
import io.browserservice.api.dto.SessionResponse;
import io.browserservice.api.dto.SessionStateResponse;
import io.browserservice.api.service.SessionService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

// No resource class may use "/v1/sessions/{id}" as its class path: RESTEasy Reactive would send
// GET and DELETE of a session to that class and not fall back to this one. Put {id} on the methods.
@Path("/v1/sessions")
@Tag(name = "Sessions", description = "Session lifecycle")
public class SessionsController {

  private final SessionService sessionService;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public SessionsController(
      SessionService sessionService, CallerContext callers, RequestValidator requestValidator) {
    this.sessionService = sessionService;
    this.callers = callers;
    this.requestValidator = requestValidator;
  }

  @POST
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Create a browser session", operationId = "createSession")
  @APIResponses({
    @APIResponse(
        responseCode = "201",
        description = "Created",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = SessionResponse.class))),
    @APIResponse(
        responseCode = "400",
        description = "Validation failed",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "429",
        description = "Concurrent session cap exceeded",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "502",
        description = "Upstream hub unavailable",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "503",
        description = "Every Selenium replica is at capacity",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public Response create(CreateSessionRequest req) {
    SessionResponse session = sessionService.create(requestValidator.validate(req), callers.id());
    return Response.status(Response.Status.CREATED).entity(session).build();
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "List active sessions", operationId = "listSessions")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        description = "Session list",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = SessionListResponse.class)))
  })
  public SessionListResponse list() {
    return sessionService.list(callers.id());
  }

  /** Returns the current state of the session owned by the caller. */
  @GET
  @Path("{id}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Describe a session", operationId = "getSession")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        description = "Session state",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = SessionStateResponse.class))),
    @APIResponse(
        responseCode = "404",
        description = "Session not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public SessionStateResponse get(@PathParam("id") UUID id) {
    return sessionService.describe(id, callers.id());
  }

  /** Closes the session owned by the caller. */
  @DELETE
  @Path("{id}")
  @Operation(summary = "Close a session", operationId = "deleteSession")
  @APIResponses({
    @APIResponse(responseCode = "204", description = "Closed"),
    @APIResponse(
        responseCode = "404",
        description = "Session not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public void delete(@PathParam("id") UUID id) {
    sessionService.close(id, callers.id());
  }
}
