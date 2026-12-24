package io.browserservice.api.controller;

import io.browserservice.api.dto.DomRemoveRequest;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/v1/sessions")
@Tag(name = "DOM", description = "Direct DOM manipulation helpers")
public class DomController {

  private final BrowserOperationsService service;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public DomController(
      BrowserOperationsService service, CallerContext callers, RequestValidator requestValidator) {
    this.service = service;
    this.callers = callers;
    this.requestValidator = requestValidator;
  }

  @POST
  @Path("{id}/dom/remove")
  @Operation(
      summary = "Remove DOM overlays by preset or class name",
      operationId = "removeDomElement")
  @APIResponses({
    @APIResponse(responseCode = "204", description = "Removed (idempotent)"),
    @APIResponse(
        responseCode = "400",
        description = "Validation failed",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "404",
        description = "Session not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "409",
        description = "Mobile session (desktop required)",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public void remove(@PathParam("id") UUID id, DomRemoveRequest req) {
    service.removeDom(id, callers.id(), requestValidator.validate(req));
  }
}
