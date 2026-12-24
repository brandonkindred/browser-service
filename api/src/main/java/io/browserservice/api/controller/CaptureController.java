package io.browserservice.api.controller;

import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CaptureResponse;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.web.CallerContext;
import io.browserservice.api.web.ContentTypeRequired;
import jakarta.validation.Valid;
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

@Path("/v1/capture")
@Tag(name = "Capture", description = "One-shot navigate + capture + close")
public class CaptureController {

  private final CaptureService service;
  private final CallerContext callers;

  public CaptureController(CaptureService service, CallerContext callers) {
    this.service = service;
    this.callers = callers;
  }

  @POST
  @ContentTypeRequired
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
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public CaptureResponse capture(@Valid CaptureRequest req) {
    return service.capture(req, callers.id());
  }

  @GET
  @Path("/{captureId}/screenshot")
  @Produces("image/png")
  @Operation(summary = "Fetch a deferred capture screenshot", operationId = "getCaptureScreenshot")
  @APIResponses({
    @APIResponse(responseCode = "200", description = "PNG bytes"),
    @APIResponse(
        responseCode = "404",
        description = "Capture not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "410",
        description = "Capture expired",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public byte[] getScreenshot(@PathParam("captureId") UUID captureId) {
    return service.fetchScreenshot(captureId, callers.id()).pngBytes();
  }
}
