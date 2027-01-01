package io.browserservice.api.dto;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

// The name registers the schema: the spec needs it, and no controller refers to this class.
@Schema(
    name = "ErrorResponse",
    description = "Uniform error envelope returned for non-2xx responses.")
public record ErrorResponse(@Schema(description = "Error detail payload.") ErrorDetail error) {}
