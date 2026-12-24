package io.browserservice.api.dto;

import java.util.Map;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

@Schema(description = "Resolved element state including handle, visibility, attributes, and rect.")
public record ElementStateResponse(
    @Schema(description = "Opaque handle for subsequent calls") String elementHandle,
    @Schema(description = "Whether the element exists in the DOM") boolean found,
    @Schema(description = "Whether the element is displayed to the user") boolean displayed,
    @Schema(
            description =
                "Attributes by name. Each value is the attribute split on spaces and written as a "
                    + "bracketed, comma-separated list, such as [btn, primary]. An empty "
                    + "attribute is [].")
        Map<String, String> attributes,
    @Schema(description = "Element bounding rect", nullable = true) Rect rect) {}
