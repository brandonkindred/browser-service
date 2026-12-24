package io.browserservice.api.controller;

import io.browserservice.api.dto.HealthResponse;
import io.browserservice.api.dto.ReadinessResponse;
import io.browserservice.api.service.ReadinessService;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/")
@Tag(name = "Ops", description = "Health, readiness, metrics")
public class OpsController {

  private final ReadinessService readinessService;

  public OpsController(ReadinessService readinessService) {
    this.readinessService = readinessService;
  }

  @GET
  @Path("/healthz")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Liveness probe", operationId = "healthz")
  public HealthResponse healthz() {
    return HealthResponse.ok();
  }

  @GET
  @Path("/readyz")
  @Operation(summary = "Readiness probe", operationId = "readyz")
  @APIResponse(
      responseCode = "200",
      description = "OK",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON,
              schema = @Schema(implementation = ReadinessResponse.class)))
  public Response readyz() {
    ReadinessResponse body = readinessService.probe();
    Response.Status status =
        "ready".equals(body.status()) ? Response.Status.OK : Response.Status.SERVICE_UNAVAILABLE;
    return Response.status(status).entity(body).build();
  }
}
