package io.browserservice.api.controller;

import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CaptureResponse;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.ParameterIn;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/v1/capture")
@Tag(name = "Capture", description = "One-shot navigate + capture + close")
public class CaptureController {

  private final CaptureService service;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public CaptureController(
      CaptureService service, CallerContext callers, RequestValidator requestValidator) {
    this.requestValidator = requestValidator;
    this.service = service;
    this.callers = callers;
  }

  @POST
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Capture a URL end-to-end in a single call", operationId = "capture")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = CaptureResponse.class))),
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
        description = "Upstream unavailable",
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
  public CaptureResponse capture(CaptureRequest req) {
    return service.capture(requestValidator.validate(req), callers.id());
  }

  @GET
  @Path("/{captureId}/screenshot")
  @Produces("image/png")
  @Operation(summary = "Fetch a deferred capture screenshot", operationId = "getCaptureScreenshot")
  @Parameter(name = "captureId", in = ParameterIn.PATH, schema = @Schema(ref = "UUID"))
  @APIResponses({
    @APIResponse(responseCode = "200", description = "PNG bytes"),
    @APIResponse(
        responseCode = "400",
        description = "Validation failed",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "404",
        description = "Capture not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "410",
        description = "Capture expired (capture_expired) or evicted (capture_evicted)",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  // String, not UUID: a failed path conversion would be a 404 instead of the WebSocket API's error.
  public byte[] getScreenshot(@PathParam("captureId") String captureId) {
    UUID id = requestValidator.uuid(captureId, "capture_id");
    return service.fetchScreenshot(id, callers.id()).pngBytes();
  }
}
