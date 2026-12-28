package io.browserservice.api.dto;

import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

@Schema(description = "One-shot capture result.")
public record CaptureResponse(
    @Schema(
            description =
                "Capture identifier usable to fetch the bytes later. A BASE64 capture is not"
                    + " stored, so its id cannot be fetched.")
        UUID captureId,
    @Schema(description = "URL after the load completed") String currentUrl,
    @Schema(description = "Screenshot reference") CaptureScreenshotRef screenshot,
    @Schema(description = "Page HTML source (when include_source=true)", nullable = true)
        String source,
    @Schema(description = "Resolved element state (when xpath is set)", nullable = true)
        ElementStateResponse element) {}
