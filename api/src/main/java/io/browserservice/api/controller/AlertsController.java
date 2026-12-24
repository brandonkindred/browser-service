package io.browserservice.api.controller;

import io.browserservice.api.dto.AlertRespondRequest;
import io.browserservice.api.dto.AlertStateResponse;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.service.AlertService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import io.browserservice.api.web.ContentTypeRequired;
import jakarta.ws.rs.GET;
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
@Tag(name = "Alerts", description = "Browser alert detection and response")
public class AlertsController {

  private final AlertService service;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public AlertsController(
      AlertService service, CallerContext callers, RequestValidator requestValidator) {
    this.requestValidator = requestValidator;
    this.service = service;
    this.callers = callers;
  }

  @GET
  @Path("{id}/alert")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Detect the current alert, if any", operationId = "getAlert")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = AlertStateResponse.class))),
    @APIResponse(
        responseCode = "404",
        description = "Session not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public AlertStateResponse getAlert(@PathParam("id") UUID id) {
    return service.getAlert(id, callers.id());
  }

  @POST
  @Path("{id}/alert/respond")
  @ContentTypeRequired
  @Operation(summary = "Respond to the current alert", operationId = "respondToAlert")
  @APIResponses({
    @APIResponse(responseCode = "204", description = "Alert handled (idempotent)"),
    @APIResponse(
        responseCode = "404",
        description = "Session not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public void respond(@PathParam("id") UUID id, AlertRespondRequest req) {
    service.respond(id, callers.id(), requestValidator.validate(req));
  }
}
