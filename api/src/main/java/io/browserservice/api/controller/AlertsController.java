package io.browserservice.api.controller;

import io.browserservice.api.dto.AlertRespondRequest;
import io.browserservice.api.dto.AlertStateResponse;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.service.AlertService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import jakarta.ws.rs.core.MediaType;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/sessions")
@Tag(name = "Alerts", description = "Browser alert detection and response")
public class AlertsController {

  private final AlertService service;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public AlertsController(
      AlertService service, CallerContext callers, RequestValidator requestValidator) {
    this.service = service;
    this.callers = callers;
    this.requestValidator = requestValidator;
  }

  @GetMapping("/{id}/alert")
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
  public AlertStateResponse getAlert(@PathVariable UUID id) {
    return service.getAlert(id, callers.id());
  }

  @PostMapping("/{id}/alert/respond")
  @ResponseStatus(HttpStatus.NO_CONTENT)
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
  public void respond(@PathVariable UUID id, @RequestBody AlertRespondRequest req) {
    service.respond(id, callers.id(), requestValidator.validate(req));
  }
}
