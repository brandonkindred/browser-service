package io.browserservice.api.controller;

import io.browserservice.api.dto.ElementActionRequest;
import io.browserservice.api.dto.ElementStateResponse;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.dto.FindElementRequest;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import io.browserservice.api.web.ContentTypeRequired;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/v1/sessions")
@Tag(name = "Elements", description = "Find elements and perform desktop actions")
public class ElementsController {

  private final ElementOperationsService service;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public ElementsController(
      ElementOperationsService service, CallerContext callers, RequestValidator requestValidator) {
    this.requestValidator = requestValidator;
    this.service = service;
    this.callers = callers;
  }

  @POST
  @Path("{id}/element/find")
  @ContentTypeRequired
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Locate an element by XPath", operationId = "findElement")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ElementStateResponse.class))),
    @APIResponse(
        responseCode = "404",
        description = "Session not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public ElementStateResponse find(@PathParam("id") UUID id, FindElementRequest req) {
    return service.find(id, callers.id(), requestValidator.validate(req));
  }

  @POST
  @Path("{id}/element/action")
  @ContentTypeRequired
  @Operation(
      summary = "Perform a desktop action on an element",
      operationId = "performElementAction")
  @APIResponses({
    @APIResponse(responseCode = "204", description = "Action performed"),
    @APIResponse(
        responseCode = "404",
        description = "Session or element handle not found",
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
  public void action(@PathParam("id") UUID id, ElementActionRequest req) {
    service.action(id, callers.id(), requestValidator.validate(req));
  }
}
