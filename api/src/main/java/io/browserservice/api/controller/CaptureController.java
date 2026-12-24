package io.browserservice.api.controller;

import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CaptureResponse;
import io.browserservice.api.dto.ErrorResponse;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.web.CallerContext;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.ParameterIn;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/capture")
@Tag(name = "Capture", description = "One-shot navigate + capture + close")
public class CaptureController {

  private final CaptureService service;
  private final CallerContext callers;
  private final RequestValidator requestValidator;

  public CaptureController(
      CaptureService service, CallerContext callers, RequestValidator requestValidator) {
    this.service = service;
    this.callers = callers;
    this.requestValidator = requestValidator;
  }

  @PostMapping
  @Operation(summary = "Capture a URL end-to-end in a single call", operationId = "capture")
  @APIResponses({
    @APIResponse(
        responseCode = "200",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = CaptureResponse.class))),
    @APIResponse(
        responseCode = "400",
        description = "Validation failed",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "429",
        description = "Concurrent session cap exceeded",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "502",
        description = "Upstream unavailable",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  public CaptureResponse capture(@RequestBody CaptureRequest req) {
    return service.capture(requestValidator.validate(req), callers.id());
  }

  @GetMapping(value = "/{captureId}/screenshot", produces = MediaType.IMAGE_PNG_VALUE)
  @Operation(summary = "Fetch a deferred capture screenshot", operationId = "getCaptureScreenshot")
  @Parameter(name = "captureId", in = ParameterIn.PATH, schema = @Schema(ref = "UUID"))
  @APIResponses({
    @APIResponse(responseCode = "200", description = "PNG bytes"),
    @APIResponse(
        responseCode = "400",
        description = "Validation failed",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "404",
        description = "Capture not found",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class))),
    @APIResponse(
        responseCode = "410",
        description = "Capture expired",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class)))
  })
  // byte[], not ResponseEntity<byte[]>: quarkus-spring-web writes the latter as the array's
  // toString().
  // String, not UUID: a failed path conversion would be a 404 instead of the WebSocket API's error.
  public byte[] getScreenshot(@PathVariable String captureId) {
    UUID id = requestValidator.uuid(captureId, "capture_id");
    return service.fetchScreenshot(id, callers.id()).pngBytes();
  }
}
