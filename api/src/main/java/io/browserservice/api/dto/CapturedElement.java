package io.browserservice.api.dto;

import java.util.Map;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** The state of an element as a capture reports it. */
@Schema(
    description =
        "State of an element in a capture. There is no handle, because the capture's session is"
            + " closed before the response is sent.")
public record CapturedElement(
    @Schema(description = "Whether the element exists in the DOM") boolean found,
    @Schema(description = "Whether the element is displayed to the user") boolean displayed,
    @Schema(
            description =
                "Attributes by name. Each value is the attribute split on spaces and written as a "
                    + "bracketed, comma-separated list, such as [btn, primary]. An empty "
                    + "attribute is [].")
        Map<String, String> attributes,
    @Schema(description = "Element bounding rect", nullable = true) Rect rect) {}
