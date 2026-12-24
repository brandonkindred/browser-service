package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

/** Every Selenium replica is at capacity, so no new browser can be opened. */
public class GridExhaustedException extends ApiException {
  private static final long serialVersionUID = 1L;

  /** Describes the pool that had no room. */
  public GridExhaustedException(int replicas, int capacityPerReplica) {
    super(
        "grid_exhausted",
        Response.Status.SERVICE_UNAVAILABLE,
        "all Selenium replicas are at capacity",
        Map.of("replicas", replicas, "capacity_per_replica", capacityPerReplica));
  }
}
