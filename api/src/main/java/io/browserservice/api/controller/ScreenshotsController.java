package io.browserservice.api.controller;

import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.dto.ElementScreenshotRequest;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.dto.ScreenshotBase64Response;
import io.browserservice.api.dto.ScreenshotRequest;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import io.browserservice.api.web.ContentTypeRequired;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/v1/sessions")
@Tag(name = "Screenshots", description = "Page and element screenshots")
public class ScreenshotsController {

  private static final String PNG = "image/png";

  private final BrowserOperationsService browserOps;
  private final ElementOperationsService elementOps;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public ScreenshotsController(
      BrowserOperationsService browserOps,
      ElementOperationsService elementOps,
      CallerContext callers,
      RequestValidator requestValidator) {
    this.requestValidator = requestValidator;
    this.browserOps = browserOps;
    this.elementOps = elementOps;
    this.callers = callers;
  }

  static {
    // Eagerly load the PNG writer to avoid ServiceLoader edge cases under virtual threads.
    ImageIO.scanForPlugins();
  }

  @POST
  @Path("{id}/screenshot")
  @ContentTypeRequired
  @Produces({PNG, MediaType.APPLICATION_JSON})
  @Operation(summary = "Capture a page screenshot", operationId = "captureScreenshot")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        description = "PNG bytes or base64 JSON",
        content = {
          @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema),
          @Content(mediaType = PNG, schema = @Schema)
        }),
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
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public Response capture(@PathParam("id") UUID id, ScreenshotRequest req) {
    requestValidator.validate(req);
    ScreenshotPng screenshot = browserOps.pageScreenshot(id, callers.id(), req.strategy());
    return respond(screenshot, req.encoding());
  }

  /** Captures a single-element screenshot using a handle returned by {@code /element/find}. */
  @POST
  @Path("{id}/element/screenshot")
  @ContentTypeRequired
  @Produces({PNG, MediaType.APPLICATION_JSON})
  @Operation(
      summary = "Capture a screenshot of a single element",
      operationId = "captureElementScreenshot")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        description = "PNG bytes or base64 JSON",
        content = {
          @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema),
          @Content(mediaType = PNG, schema = @Schema)
        }),
    @APIResponse(
        responseCode = "404",
        description = "Session or element handle not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public Response captureElement(@PathParam("id") UUID id, ElementScreenshotRequest req) {
    return respond(
        elementOps.elementScreenshot(id, callers.id(), requestValidator.validate(req)),
        req.encoding());
  }

  private static Response respond(ScreenshotPng screenshot, PngEncoding encoding) {
    byte[] pngBytes = screenshot.png();
    if (encoding == PngEncoding.BASE64) {
      // Explicit, or a request without an Accept header gets this JSON labelled image/png.
      return Response.ok(
              new ScreenshotBase64Response(
                  Base64.getEncoder().encodeToString(pngBytes),
                  screenshot.width(),
                  screenshot.height()),
              MediaType.APPLICATION_JSON_TYPE)
          .build();
    }
    return Response.ok(pngBytes, PNG).build();
  }
}
