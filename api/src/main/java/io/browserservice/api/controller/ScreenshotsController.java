package io.browserservice.api.controller;

import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.dto.ScreenshotBase64Response;
import io.browserservice.api.dto.ScreenshotRequest;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Page-level screenshot only. The element-level variant lives on
// ElementScreenshotsController — hosting both POST methods on one class trips a
// quarkus-spring-web path-merge bug where the second mapping fails to dispatch.
@RestController
@RequestMapping("/v1/sessions")
@Tag(name = "Screenshots", description = "Page and element screenshots")
public class ScreenshotsController {

  private final BrowserOperationsService browserOps;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public ScreenshotsController(
      BrowserOperationsService browserOps,
      CallerContext callers,
      RequestValidator requestValidator) {
    this.browserOps = browserOps;
    this.callers = callers;
    this.requestValidator = requestValidator;
  }

  static {
    // Eagerly load the PNG writer to avoid ServiceLoader edge cases under virtual threads.
    ImageIO.scanForPlugins();
  }

  @PostMapping(
      value = "/{id}/screenshot",
      produces = {MediaType.IMAGE_PNG_VALUE, MediaType.APPLICATION_JSON_VALUE})
  @Operation(summary = "Capture a page screenshot", operationId = "captureScreenshot")
  @APIResponses({
    @APIResponse(responseCode = "200", description = "PNG bytes or base64 JSON"),
    @APIResponse(
        responseCode = "400",
        description = "Validation failed",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "404",
        description = "Session not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public ResponseEntity<?> capture(@PathVariable UUID id, @RequestBody ScreenshotRequest req) {
    requestValidator.validate(req);
    ScreenshotPng screenshot = browserOps.pageScreenshot(id, callers.id(), req.strategy());
    return respond(screenshot, req.encoding());
  }

  static ResponseEntity<?> respond(ScreenshotPng screenshot, PngEncoding encoding) {
    byte[] pngBytes = screenshot.png();
    if (encoding == PngEncoding.BASE64) {
      // Explicit, or a request without an Accept header gets this JSON labelled image/png.
      return ResponseEntity.ok()
          .contentType(MediaType.APPLICATION_JSON)
          .body(
              new ScreenshotBase64Response(
                  Base64.getEncoder().encodeToString(pngBytes),
                  screenshot.width(),
                  screenshot.height()));
    }
    return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(pngBytes);
  }
}
