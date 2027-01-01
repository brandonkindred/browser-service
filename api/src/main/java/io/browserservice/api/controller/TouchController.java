package io.browserservice.api.controller;

import io.browserservice.api.dto.ElementTouchRequest;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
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
  @Operation(
      summary = "Perform a mobile touch gesture on an element",
      operationId = "performElementTouch")
  @APIResponse(responseCode = "204", description = "Gesture performed")
  public void touch(@PathParam("id") UUID id, ElementTouchRequest req) {
    service.touch(id, callers.id(), requestValidator.validate(req));
  }
}
