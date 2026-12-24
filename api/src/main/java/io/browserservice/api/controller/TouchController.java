package io.browserservice.api.controller;

import io.browserservice.api.dto.ElementTouchRequest;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import io.browserservice.api.web.ContentTypeRequired;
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
@Tag(name = "Touch", description = "Mobile touch gestures")
public class TouchController {

  private final ElementOperationsService service;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public TouchController(
      ElementOperationsService service, CallerContext callers, RequestValidator requestValidator) {
    this.requestValidator = requestValidator;
    this.service = service;
    this.callers = callers;
  }

  @POST
  @Path("{id}/element/touch")
  @ContentTypeRequired
  @Operation(
      summary = "Perform a mobile touch gesture on an element",
      operationId = "performElementTouch")
  @APIResponses({
    @APIResponse(responseCode = "204", description = "Gesture performed"),
    @APIResponse(
        responseCode = "404",
        description = "Session or element handle not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "409",
        description = "Desktop session (mobile required)",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public void touch(@PathParam("id") UUID id, ElementTouchRequest req) {
    service.touch(id, callers.id(), requestValidator.validate(req));
  }
}
