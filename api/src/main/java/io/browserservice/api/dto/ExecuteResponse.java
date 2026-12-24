package io.browserservice.api.dto;

import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

@Schema(description = "Result of a JavaScript execution.")
public record ExecuteResponse(
    @Schema(
            description = "JSON-serialized result of the script",
            type = SchemaType.OBJECT,
            nullable = true)
        Object result) {}
