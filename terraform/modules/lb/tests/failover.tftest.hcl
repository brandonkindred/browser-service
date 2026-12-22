# Policy: the load balancer serves exactly one region at a time.

mock_provider "google" {}

variables {
  project_id             = "test-project"
  region                 = "us-central1"
  name                   = "bs-test"
  cloud_run_service_name = "api"
  domains                = ["api.example.com"]
  blocked_region_codes   = []
  dr_region              = "us-east4"
  dr_service_name        = "api"
}

run "standby_is_detached" {
  command = apply

  assert {
    condition     = [for b in google_compute_backend_service.api.backend : b.group] == [google_compute_region_network_endpoint_group.api.id]
    error_message = "Only the primary region may serve."
  }
}

run "failover_moves_all_traffic" {
  command = apply

  variables {
    serve_from_dr = true
  }

  assert {
    condition     = [for b in google_compute_backend_service.api.backend : b.group] == [google_compute_region_network_endpoint_group.dr[0].id]
    error_message = "Only the DR region may serve after failover."
  }
}
